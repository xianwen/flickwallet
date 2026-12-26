use k256::ecdsa::{RecoveryId, Signature, VerifyingKey};

use super::address::{self, Address};
use super::proto::{Field, Value, read_fields};
use super::tx::{
    self, Parsed, TRANSFER_CONTRACT, TRANSFER_TYPE_URL, TRIGGER_SMART_CONTRACT, TRIGGER_TYPE_URL, TronPlan,
};
use super::{MAX_FEE_LIMIT_SUN, known_tokens};
use crate::chain::Network;
use crate::error::{CoreError, Result};
use crate::eth::abi::TRANSFER_SELECTOR;

fn mismatch(field: &str) -> CoreError {
    CoreError::SignedTxMismatch { field: field.to_owned() }
}

const HALF_N: [u8; 32] = [
    0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x5d, 0x57, 0x6e,
    0x73, 0x57, 0xa4, 0x50, 0x1d, 0xdf, 0xe9, 0x2f, 0x46, 0x68, 0x1b, 0x20, 0xa0,
];

fn shape<'a>(bytes: &'a [u8], numbers: &[u64], field: &str) -> Result<Vec<Field<'a>>> {
    let fields = read_fields(bytes).map_err(|_| mismatch("protobuf"))?;
    if fields.len() != numbers.len() || fields.iter().zip(numbers).any(|(f, n)| f.number != *n) {
        return Err(mismatch(field));
    }
    Ok(fields)
}

fn bytes<'a>(f: &Field<'a>, field: &str) -> Result<&'a [u8]> {
    match f.value {
        Value::Bytes(b) => Ok(b),
        Value::Varint(_) => Err(mismatch(field)),
    }
}

fn varint(f: &Field<'_>, field: &str) -> Result<u64> {
    match f.value {
        Value::Varint(v) => Ok(v),
        Value::Bytes(_) => Err(mismatch(field)),
    }
}

fn addr(f: &Field<'_>, field: &str) -> Result<Address> {
    bytes(f, field)?.try_into().map_err(|_| mismatch(field))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Decoded {
    pub ref_block_bytes: Vec<u8>,
    pub ref_block_hash: Vec<u8>,
    pub expiration: u64,
    pub timestamp: u64,
    pub fee_limit: Option<u64>,
    pub kind: u64,
    pub type_url: Vec<u8>,
    pub owner: Address,
    pub target: Address,
    pub amount: Option<u64>,
    pub data: Option<Vec<u8>>,
    pub signature: [u8; 65],
    pub txid: [u8; 32],
}

pub fn decode_signed(raw: &[u8]) -> Result<Decoded> {
    let top = shape(raw, &[1, 2], "protobuf")?;
    let raw_data = bytes(&top[0], "protobuf")?;
    let signature: [u8; 65] = bytes(&top[1], "signature")?.try_into().map_err(|_| mismatch("signature"))?;

    let fields = read_fields(raw_data).map_err(|_| mismatch("protobuf"))?;
    let with_fee = fields.len() == 6;
    let r = shape(raw_data, if with_fee { &[1, 4, 8, 11, 14, 18] } else { &[1, 4, 8, 11, 14] }, "protobuf")?;

    let contract = shape(bytes(&r[3], "contract")?, &[1, 2], "contract")?;
    let kind = varint(&contract[0], "contract")?;
    let any = shape(bytes(&contract[1], "contract")?, &[1, 2], "contract")?;
    let type_url = bytes(&any[0], "contract")?.to_vec();
    let value = bytes(&any[1], "contract")?;
    let (owner, target, amount, data) = match kind {
        TRANSFER_CONTRACT => {
            let c = shape(value, &[1, 2, 3], "contract")?;
            (addr(&c[0], "from")?, addr(&c[1], "to")?, Some(varint(&c[2], "amount")?), None)
        }
        TRIGGER_SMART_CONTRACT => {
            let c = shape(value, &[1, 2, 4], "contract")?;
            (addr(&c[0], "from")?, addr(&c[1], "token")?, None, Some(bytes(&c[2], "data")?.to_vec()))
        }
        _ => return Err(mismatch("contract")),
    };
    Ok(Decoded {
        ref_block_bytes: bytes(&r[0], "ref_block")?.to_vec(),
        ref_block_hash: bytes(&r[1], "ref_block")?.to_vec(),
        expiration: varint(&r[2], "expiration")?,
        timestamp: varint(&r[4], "timestamp")?,
        fee_limit: if with_fee { Some(varint(&r[5], "fee_limit")?) } else { None },
        kind,
        type_url,
        owner,
        target,
        amount,
        data,
        signature,
        txid: tx::txid(raw_data),
    })
}

pub fn recover_from(d: &Decoded) -> Result<Address> {
    let v = d.signature[64];
    if v != 27 && v != 28 {
        return Err(mismatch("signature"));
    }
    if d.signature[32..64] > HALF_N[..] {
        return Err(mismatch("signature"));
    }
    let sig = Signature::from_slice(&d.signature[..64]).map_err(|_| mismatch("signature"))?;
    let recid = RecoveryId::new(v == 28, false);
    let key = VerifyingKey::recover_from_prehash(&d.txid, &sig, recid).map_err(|_| mismatch("signature"))?;
    Ok(address::from_verifying_key(&key))
}

fn compare(network: Network, p: &Parsed, d: &Decoded) -> Result<()> {
    if d.ref_block_bytes != p.ref_block_bytes || d.ref_block_hash != p.ref_block_hash {
        return Err(mismatch("ref_block"));
    }
    if d.expiration != p.expiration {
        return Err(mismatch("expiration"));
    }
    if d.timestamp != p.timestamp {
        return Err(mismatch("timestamp"));
    }
    if d.owner != p.from {
        return Err(mismatch("from"));
    }
    match &p.token {
        None => {
            if d.kind != TRANSFER_CONTRACT || d.type_url != TRANSFER_TYPE_URL.as_bytes() || d.fee_limit.is_some() {
                return Err(mismatch("contract"));
            }
            if d.target != p.to {
                return Err(mismatch("to"));
            }
            if d.amount != Some(p.amount) {
                return Err(mismatch("amount"));
            }
        }
        Some(token) => {
            if d.kind != TRIGGER_SMART_CONTRACT || d.type_url != TRIGGER_TYPE_URL.as_bytes() {
                return Err(mismatch("contract"));
            }
            if d.target != *token || !known_tokens(network).contains(&d.target) || d.target == p.to {
                return Err(mismatch("token"));
            }
            match d.fee_limit {
                Some(f) if f == p.fee_limit && (1..=MAX_FEE_LIMIT_SUN).contains(&f) => {}
                _ => return Err(mismatch("fee_limit")),
            }
            let data = d.data.as_deref().unwrap_or_default();
            if data.len() != 68 || data[..4] != TRANSFER_SELECTOR || data[4..16] != [0u8; 12] {
                return Err(mismatch("data"));
            }
            if data[16..36] != p.to[1..] {
                return Err(mismatch("to"));
            }
            if data[36..60] != [0u8; 24] || data[60..68] != p.amount.to_be_bytes() {
                return Err(mismatch("amount"));
            }
            if data != tx::trc20_transfer(&p.to, p.amount) {
                return Err(mismatch("data"));
            }
        }
    }
    Ok(())
}

pub fn verify_signed(network: Network, plan: &TronPlan, id: &str, raw: &[u8]) -> Result<()> {
    let p = tx::parse_plan(network, plan)?;
    let d = decode_signed(raw)?;
    compare(network, &p, &d)?;
    if crate::codec::hex_lower(&d.txid) != id {
        return Err(mismatch("txid"));
    }
    if recover_from(&d)? != p.from {
        return Err(mismatch("from"));
    }
    Ok(())
}
