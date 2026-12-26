use k256::ecdsa::SigningKey;
use sha2::{Digest, Sha256};

use super::address::{self, Address, ZERO};
use super::proto::{put_bytes, put_uint};
use super::{MAX_FEE_LIMIT_SUN, MAX_VALIDITY_MS, known_tokens};
use crate::chain::Network;
use crate::codec::hex_lower;
use crate::error::{CoreError, Result, encoding};

pub const TRANSFER_CONTRACT: u64 = 1;
pub const TRIGGER_SMART_CONTRACT: u64 = 31;
pub const TRANSFER_TYPE_URL: &str = "type.googleapis.com/protocol.TransferContract";
pub const TRIGGER_TYPE_URL: &str = "type.googleapis.com/protocol.TriggerSmartContract";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TronPlan {
    pub from: String,
    pub to: String,
    pub amount: u64,
    pub token: Option<String>,
    pub fee_limit_sun: u64,
    pub ref_block_num: u64,
    pub ref_block_id: String,
    pub timestamp_ms: u64,
    pub expiration_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Parsed {
    pub from: Address,
    pub to: Address,
    pub token: Option<Address>,
    pub amount: u64,
    pub fee_limit: u64,
    pub ref_block_bytes: [u8; 2],
    pub ref_block_hash: [u8; 8],
    pub timestamp: u64,
    pub expiration: u64,
}

fn parse_block_id(num: u64, id: &str) -> Result<([u8; 2], [u8; 8])> {
    if id.len() != 64 || !id.bytes().all(|c| c.is_ascii_hexdigit()) {
        return Err(encoding("ref block id must be 64 hex characters"));
    }
    let mut bytes = [0u8; 32];
    for (i, b) in bytes.iter_mut().enumerate() {
        *b = u8::from_str_radix(&id[2 * i..2 * i + 2], 16).map_err(|_| encoding("bad ref block id"))?;
    }
    if bytes[..8] != num.to_be_bytes() {
        return Err(encoding("ref block id does not start with its number"));
    }
    let mut num_bytes = [0u8; 2];
    num_bytes.copy_from_slice(&bytes[6..8]);
    let mut hash = [0u8; 8];
    hash.copy_from_slice(&bytes[8..16]);
    Ok((num_bytes, hash))
}

pub fn parse_plan(network: Network, plan: &TronPlan) -> Result<Parsed> {
    let from = address::parse(&plan.from)?;
    let to = address::parse(&plan.to)?;
    if from == ZERO || to == ZERO {
        return Err(CoreError::ZeroAddress);
    }
    let token = match &plan.token {
        None => None,
        Some(t) => {
            let contract = address::parse(t)?;
            if contract == ZERO {
                return Err(CoreError::ZeroAddress);
            }
            if !known_tokens(network).contains(&contract) {
                return Err(CoreError::UnknownToken);
            }
            Some(contract)
        }
    };
    if known_tokens(network).contains(&to) {
        return Err(CoreError::RecipientIsToken);
    }
    if plan.amount == 0 {
        return Err(encoding("amount must be above zero"));
    }
    if plan.amount > i64::MAX as u64 {
        return Err(encoding("amount above int64"));
    }
    match token {
        None if plan.fee_limit_sun != 0 => return Err(encoding("a TRX send has no fee limit")),
        Some(_) if plan.fee_limit_sun == 0 => return Err(encoding("a token send needs a fee limit")),
        Some(_) if plan.fee_limit_sun > MAX_FEE_LIMIT_SUN => return Err(CoreError::FeeTooHigh),
        _ => {}
    }
    if plan.timestamp_ms == 0 || plan.expiration_ms > i64::MAX as u64 {
        return Err(encoding("bad timestamp or expiration"));
    }
    match plan.expiration_ms.checked_sub(plan.timestamp_ms) {
        Some(window) if window > 0 && window <= MAX_VALIDITY_MS => {}
        _ => return Err(encoding("expiration must be after the timestamp, within 24 hours")),
    }
    let (ref_block_bytes, ref_block_hash) = parse_block_id(plan.ref_block_num, &plan.ref_block_id)?;
    Ok(Parsed {
        from,
        to,
        token,
        amount: plan.amount,
        fee_limit: plan.fee_limit_sun,
        ref_block_bytes,
        ref_block_hash,
        timestamp: plan.timestamp_ms,
        expiration: plan.expiration_ms,
    })
}

pub fn trc20_transfer(to: &Address, amount: u64) -> Vec<u8> {
    let mut value = [0u8; 32];
    value[24..].copy_from_slice(&amount.to_be_bytes());
    crate::eth::abi::erc20_transfer(&address::evm_bytes(to), &value)
}

pub fn raw_data(p: &Parsed) -> Vec<u8> {
    #[cfg(test)]
    let faulty = fault::apply(p);
    #[cfg(test)]
    let p = faulty.as_ref().unwrap_or(p);
    let (kind, type_url, value) = match &p.token {
        None => {
            let mut c = Vec::with_capacity(48);
            put_bytes(&mut c, 1, &p.from);
            put_bytes(&mut c, 2, &p.to);
            put_uint(&mut c, 3, p.amount);
            (TRANSFER_CONTRACT, TRANSFER_TYPE_URL, c)
        }
        Some(contract) => {
            let mut c = Vec::with_capacity(116);
            put_bytes(&mut c, 1, &p.from);
            put_bytes(&mut c, 2, contract);
            put_bytes(&mut c, 4, &trc20_transfer(&p.to, p.amount));
            (TRIGGER_SMART_CONTRACT, TRIGGER_TYPE_URL, c)
        }
    };
    let mut any = Vec::with_capacity(value.len() + 56);
    put_bytes(&mut any, 1, type_url.as_bytes());
    put_bytes(&mut any, 2, &value);
    let mut contract = Vec::with_capacity(any.len() + 4);
    put_uint(&mut contract, 1, kind);
    put_bytes(&mut contract, 2, &any);
    let mut raw = Vec::with_capacity(contract.len() + 40);
    put_bytes(&mut raw, 1, &p.ref_block_bytes);
    put_bytes(&mut raw, 4, &p.ref_block_hash);
    put_uint(&mut raw, 8, p.expiration);
    put_bytes(&mut raw, 11, &contract);
    put_uint(&mut raw, 14, p.timestamp);
    put_uint(&mut raw, 18, p.fee_limit);
    raw
}

pub fn txid(raw_data: &[u8]) -> [u8; 32] {
    Sha256::digest(raw_data).into()
}

pub fn sign(p: &Parsed, key: &SigningKey) -> Result<(String, Vec<u8>)> {
    let raw = raw_data(p);
    let id = txid(&raw);
    let (sig, recid) = key.sign_prehash_recoverable(&id);
    if sig.normalize_s() != sig {
        return Err(CoreError::Internal);
    }
    let mut signature = Vec::with_capacity(65);
    signature.extend_from_slice(&sig.to_bytes());
    signature.push(27 + recid.to_byte());
    let mut tx = Vec::with_capacity(raw.len() + 72);
    put_bytes(&mut tx, 1, &raw);
    put_bytes(&mut tx, 2, &signature);
    Ok((hex_lower(&id), tx))
}

#[cfg(test)]
pub(crate) mod fault {
    use std::cell::Cell;

    use super::Parsed;

    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub(crate) enum Field {
        To,
        Amount,
        Token,
        FeeLimit,
        Expiration,
    }

    thread_local! {
        static FAULT: Cell<Option<Field>> = const { Cell::new(None) };
    }

    pub(crate) fn set(field: Field) -> Guard {
        FAULT.with(|f| f.set(Some(field)));
        Guard
    }

    pub(crate) struct Guard;

    impl Drop for Guard {
        fn drop(&mut self) {
            FAULT.with(|f| f.set(None));
        }
    }

    pub(super) fn apply(p: &Parsed) -> Option<Parsed> {
        let field = FAULT.with(Cell::get)?;
        let mut bad = p.clone();
        match field {
            Field::To => bad.to[20] ^= 1,
            Field::Amount => bad.amount += 1,
            Field::Token => {
                if let Some(t) = bad.token.as_mut() {
                    t[20] ^= 1
                }
            }
            Field::FeeLimit => bad.fee_limit += 1,
            Field::Expiration => bad.expiration += 1,
        }
        Some(bad)
    }
}
