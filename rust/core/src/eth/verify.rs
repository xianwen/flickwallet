use k256::ecdsa::{RecoveryId, Signature, VerifyingKey};

use super::evm::EvmParams;
use super::{EthRequest, abi, address, ethereum, rlp, u256};
use crate::chain::{Network, SignedTx};
use crate::error::{CoreError, Result};
use crate::keccak::keccak256;

fn mismatch(field: &str) -> CoreError {
    CoreError::SignedTxMismatch { field: field.to_owned() }
}

const HALF_N: [u8; 32] = [
    0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x5d, 0x57, 0x6e,
    0x73, 0x57, 0xa4, 0x50, 0x1d, 0xdf, 0xe9, 0x2f, 0x46, 0x68, 0x1b, 0x20, 0xa0,
];

enum Item<'a> {
    Bytes(&'a [u8]),
    List(&'a [u8]),
}

#[expect(clippy::arithmetic_side_effects, reason = "b lies in the matched range before each subtraction; lenlen <= 4")]
fn read(input: &[u8]) -> Result<(Item<'_>, &[u8])> {
    let bad = || mismatch("rlp");
    let (first, after) = input.split_first().ok_or_else(bad)?;
    let b = *first;
    let (is_list, offset, len) = match b {
        0x00..=0x7f => return Ok((Item::Bytes(std::slice::from_ref(first)), after)),
        0x80..=0xb7 => (false, 1, (b - 0x80) as usize),
        0xc0..=0xf7 => (true, 1, (b - 0xc0) as usize),
        _ => {
            let (is_list, lenlen) = if b <= 0xbf { (false, (b - 0xb7) as usize) } else { (true, (b - 0xf7) as usize) };
            if lenlen > 4 {
                return Err(bad());
            }
            let len_bytes = after.get(..lenlen).ok_or_else(bad)?;
            if len_bytes.first() == Some(&0) {
                return Err(bad());
            }
            let len = len_bytes.iter().fold(0usize, |acc, &x| (acc << 8) | x as usize);
            if len <= 55 {
                return Err(bad());
            }
            (is_list, 1 + lenlen, len)
        }
    };
    let (body, rest) = input.get(offset..).and_then(|r| r.split_at_checked(len)).ok_or_else(bad)?;
    if is_list {
        return Ok((Item::List(body), rest));
    }
    if matches!(body, [single] if *single < 0x80) {
        return Err(bad());
    }
    Ok((Item::Bytes(body), rest))
}

fn bytes<'a>(item: &Item<'a>, field: &str) -> Result<&'a [u8]> {
    match item {
        Item::Bytes(b) => Ok(b),
        Item::List(_) => Err(mismatch(field)),
    }
}

fn uint(item: &Item<'_>, field: &str) -> Result<[u8; 32]> {
    let b = bytes(item, field)?;
    if b.len() > 32 || b.first() == Some(&0) {
        return Err(mismatch(field));
    }
    let mut out = [0u8; 32];
    out.iter_mut().rev().zip(b.iter().rev()).for_each(|(o, &x)| *o = x);
    Ok(out)
}

fn uint64(item: &Item<'_>, field: &str) -> Result<u64> {
    u256::to_u64(&uint(item, field)?).ok_or_else(|| mismatch(field))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Decoded {
    pub chain_id: u64,
    pub nonce: u64,
    pub max_priority_fee_per_gas: [u8; 32],
    pub max_fee_per_gas: [u8; 32],
    pub gas_limit: u64,
    pub to: [u8; 20],
    pub value: [u8; 32],
    pub data: Vec<u8>,
    pub y_parity: u8,
    pub r: [u8; 32],
    pub s: [u8; 32],
    pub signing_hash: [u8; 32],
}

#[expect(clippy::arithmetic_side_effects, reason = "body is a suffix of body_start; capacity from a slice length")]
pub fn decode_signed(raw: &[u8]) -> Result<Decoded> {
    let Some((0x02, typed)) = raw.split_first() else {
        return Err(mismatch("type"));
    };
    let (outer, rest) = read(typed)?;
    if !rest.is_empty() {
        return Err(mismatch("rlp"));
    }
    let Item::List(mut body) = outer else { return Err(mismatch("rlp")) };
    let body_start = body;
    let mut items = Vec::with_capacity(12);
    let mut nine_end = 0;
    while !body.is_empty() {
        if items.len() == 12 {
            return Err(mismatch("rlp"));
        }
        let (item, rest) = read(body)?;
        items.push(item);
        body = rest;
        if items.len() == 9 {
            nine_end = body_start.len() - body.len();
        }
    }
    let [chain_id, nonce, max_priority_fee, max_fee, gas_limit, to, value, data, access_list, y_parity, r, s] =
        <[Item<'_>; 12]>::try_from(items).map_err(|_| mismatch("rlp"))?;
    let to: [u8; 20] = bytes(&to, "to")?.try_into().map_err(|_| mismatch("to"))?;
    match access_list {
        Item::List([]) => {}
        _ => return Err(mismatch("access_list")),
    }
    let y = uint64(&y_parity, "y_parity")?;
    if y > 1 {
        return Err(mismatch("y_parity"));
    }
    let nine = body_start.get(..nine_end).ok_or_else(|| mismatch("rlp"))?;
    let mut unsigned = Vec::with_capacity(nine.len() + 10);
    unsigned.push(0x02);
    rlp::length_prefix(nine.len(), 0xc0, 0xf7, &mut unsigned);
    unsigned.extend_from_slice(nine);
    Ok(Decoded {
        chain_id: uint64(&chain_id, "chain_id")?,
        nonce: uint64(&nonce, "nonce")?,
        max_priority_fee_per_gas: uint(&max_priority_fee, "max_priority_fee")?,
        max_fee_per_gas: uint(&max_fee, "max_fee")?,
        gas_limit: uint64(&gas_limit, "gas_limit")?,
        to,
        value: uint(&value, "value")?,
        data: bytes(&data, "data")?.to_vec(),
        y_parity: y as u8,
        r: uint(&r, "signature")?,
        s: uint(&s, "signature")?,
        signing_hash: keccak256(&unsigned),
    })
}

pub fn recover_from(d: &Decoded) -> Result<[u8; 20]> {
    if d.s > HALF_N {
        return Err(mismatch("s"));
    }
    let sig = Signature::from_scalars(d.r, d.s).map_err(|_| mismatch("signature"))?;
    let recid = RecoveryId::new(d.y_parity == 1, false);
    let key = VerifyingKey::recover_from_prehash(&d.signing_hash, &sig, recid).map_err(|_| mismatch("signature"))?;
    Ok(address::from_verifying_key(&key))
}

fn at_most(v: &[u8; 32], cap: u64) -> bool {
    u256::to_u64(v).is_some_and(|x| x <= cap)
}

pub fn verify_signed(network: Network, req: &EthRequest, signed: &SignedTx) -> Result<()> {
    verify_signed_with(ethereum(network), req, signed)
}

pub fn verify_signed_with(p: &EvmParams, req: &EthRequest, signed: &SignedTx) -> Result<()> {
    let d = decode_signed(&signed.raw)?;
    let want_chain = p.chain_id;
    if d.chain_id != want_chain || req.chain_id != want_chain {
        return Err(mismatch("chain_id"));
    }
    if d.nonce != req.nonce {
        return Err(mismatch("nonce"));
    }
    if d.max_fee_per_gas != u256::parse_decimal(&req.max_fee_wei)?
        || !at_most(&d.max_fee_per_gas, p.max_fee_per_gas_wei)
    {
        return Err(mismatch("max_fee"));
    }
    if d.max_priority_fee_per_gas != u256::parse_decimal(&req.max_priority_wei)?
        || d.max_priority_fee_per_gas > d.max_fee_per_gas
        || !at_most(&d.max_priority_fee_per_gas, p.max_priority_fee_wei)
    {
        return Err(mismatch("max_priority_fee"));
    }
    if d.gas_limit != req.gas_limit || !(p.min_gas_limit..=p.max_gas_limit).contains(&d.gas_limit) {
        return Err(mismatch("gas_limit"));
    }
    let recipient = address::parse(&req.to)?;
    if p.is_token(&recipient) {
        return Err(CoreError::RecipientIsToken);
    }
    let amount = u256::parse_decimal(&req.amount)?;
    match &req.token {
        None => {
            if d.to != recipient {
                return Err(mismatch("to"));
            }
            if d.value != amount {
                return Err(mismatch("value"));
            }
            if !d.data.is_empty() {
                return Err(mismatch("data"));
            }
        }
        Some(token) => {
            let contract = address::parse(token)?;
            if !p.is_token(&contract) {
                return Err(mismatch("token"));
            }
            if d.to != contract || d.to == recipient {
                return Err(mismatch("to"));
            }
            if d.value != [0u8; 32] {
                return Err(mismatch("value"));
            }
            let data: &[u8; 68] = d.data.as_slice().try_into().map_err(|_| mismatch("data"))?;
            if data[..4] != abi::TRANSFER_SELECTOR
                || data[4..16] != [0u8; 12]
                || data[16..36] != recipient
                || data[36..68] != amount
                || d.data != abi::erc20_transfer(&recipient, &amount)
            {
                return Err(mismatch("data"));
            }
        }
    }
    let from = address::parse(&req.from).map_err(|_| mismatch("from"))?;
    if recover_from(&d)? != from {
        return Err(mismatch("from"));
    }
    let hash = format!("0x{}", crate::codec::hex_lower(&keccak256(&signed.raw)));
    if hash != signed.hash {
        return Err(mismatch("hash"));
    }
    Ok(())
}
