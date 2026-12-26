use k256::ecdsa::{RecoveryId, Signature, VerifyingKey};

use super::{EthRequest, MAX_FEE_PER_GAS_WEI, MAX_GAS_LIMIT, MAX_PRIORITY_FEE_WEI, MIN_GAS_LIMIT, abi, address};
use super::{chain_id, known_tokens, u256};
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

fn read(input: &[u8]) -> Result<(Item<'_>, &[u8])> {
    let bad = || mismatch("rlp");
    let b = *input.first().ok_or_else(bad)?;
    let (is_list, offset, len) = match b {
        0x00..=0x7f => return Ok((Item::Bytes(&input[..1]), &input[1..])),
        0x80..=0xb7 => (false, 1, (b - 0x80) as usize),
        0xc0..=0xf7 => (true, 1, (b - 0xc0) as usize),
        _ => {
            let (is_list, lenlen) = if b <= 0xbf { (false, (b - 0xb7) as usize) } else { (true, (b - 0xf7) as usize) };
            if lenlen > 4 {
                return Err(bad());
            }
            let len_bytes = input.get(1..1 + lenlen).ok_or_else(bad)?;
            if len_bytes[0] == 0 {
                return Err(bad());
            }
            let len = len_bytes.iter().fold(0usize, |acc, &x| (acc << 8) | x as usize);
            if len <= 55 {
                return Err(bad());
            }
            (is_list, 1 + lenlen, len)
        }
    };
    let end = offset.checked_add(len).ok_or_else(bad)?;
    let body = input.get(offset..end).ok_or_else(bad)?;
    let rest = &input[end..];
    if is_list {
        return Ok((Item::List(body), rest));
    }
    if len == 1 && body[0] < 0x80 {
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
    out[32 - b.len()..].copy_from_slice(b);
    Ok(out)
}

fn uint64(item: &Item<'_>, field: &str) -> Result<u64> {
    let w = uint(item, field)?;
    if w[..24].iter().any(|&x| x != 0) {
        return Err(mismatch(field));
    }
    Ok(u64::from_be_bytes(w[24..].try_into().unwrap()))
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

pub fn decode_signed(raw: &[u8]) -> Result<Decoded> {
    if raw.first() != Some(&0x02) {
        return Err(mismatch("type"));
    }
    let (outer, rest) = read(&raw[1..])?;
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
    if items.len() != 12 {
        return Err(mismatch("rlp"));
    }
    let to: [u8; 20] = bytes(&items[5], "to")?.try_into().map_err(|_| mismatch("to"))?;
    match &items[8] {
        Item::List([]) => {}
        _ => return Err(mismatch("access_list")),
    }
    let y = uint64(&items[9], "y_parity")?;
    if y > 1 {
        return Err(mismatch("y_parity"));
    }
    let nine = &body_start[..nine_end];
    let mut unsigned = Vec::with_capacity(nine.len() + 10);
    unsigned.push(0x02);
    if nine.len() <= 55 {
        unsigned.push(0xc0 + nine.len() as u8);
    } else {
        let be = (nine.len() as u64).to_be_bytes();
        let skip = be.iter().take_while(|&&b| b == 0).count();
        unsigned.push(0xf7 + (8 - skip) as u8);
        unsigned.extend_from_slice(&be[skip..]);
    }
    unsigned.extend_from_slice(nine);
    Ok(Decoded {
        chain_id: uint64(&items[0], "chain_id")?,
        nonce: uint64(&items[1], "nonce")?,
        max_priority_fee_per_gas: uint(&items[2], "max_priority_fee")?,
        max_fee_per_gas: uint(&items[3], "max_fee")?,
        gas_limit: uint64(&items[4], "gas_limit")?,
        to,
        value: uint(&items[6], "value")?,
        data: bytes(&items[7], "data")?.to_vec(),
        y_parity: y as u8,
        r: uint(&items[10], "signature")?,
        s: uint(&items[11], "signature")?,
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
    v[..24].iter().all(|&b| b == 0) && u64::from_be_bytes(v[24..].try_into().unwrap()) <= cap
}

pub fn verify_signed(network: Network, req: &EthRequest, signed: &SignedTx) -> Result<()> {
    let d = decode_signed(&signed.raw)?;
    let want_chain = chain_id(network);
    if d.chain_id != want_chain || req.chain_id != want_chain {
        return Err(mismatch("chain_id"));
    }
    if d.nonce != req.nonce {
        return Err(mismatch("nonce"));
    }
    if d.max_fee_per_gas != u256::parse_decimal(&req.max_fee_wei)? || !at_most(&d.max_fee_per_gas, MAX_FEE_PER_GAS_WEI)
    {
        return Err(mismatch("max_fee"));
    }
    if d.max_priority_fee_per_gas != u256::parse_decimal(&req.max_priority_wei)?
        || d.max_priority_fee_per_gas > d.max_fee_per_gas
        || !at_most(&d.max_priority_fee_per_gas, MAX_PRIORITY_FEE_WEI)
    {
        return Err(mismatch("max_priority_fee"));
    }
    if d.gas_limit != req.gas_limit || !(MIN_GAS_LIMIT..=MAX_GAS_LIMIT).contains(&d.gas_limit) {
        return Err(mismatch("gas_limit"));
    }
    let recipient = address::parse(&req.to)?;
    if known_tokens(network).contains(&recipient) {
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
            if !known_tokens(network).contains(&contract) {
                return Err(mismatch("token"));
            }
            if d.to != contract || d.to == recipient {
                return Err(mismatch("to"));
            }
            if d.value != [0u8; 32] {
                return Err(mismatch("value"));
            }
            if d.data.len() != 68
                || d.data[..4] != abi::TRANSFER_SELECTOR
                || d.data[4..16] != [0u8; 12]
                || d.data[16..36] != recipient
                || d.data[36..68] != amount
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
