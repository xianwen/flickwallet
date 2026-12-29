use k256::ecdsa::VerifyingKey;

use crate::chain::AddressCheck;
use crate::codec::{base58check_encode, sha256d};
use crate::error::{CoreError, Result};

pub const PREFIX: u8 = 0x41;

pub const ZERO: [u8; 21] = {
    let mut a = [0u8; 21];
    a[0] = PREFIX;
    a
};

pub type Address = [u8; 21];

pub fn from_verifying_key(key: &VerifyingKey) -> Address {
    let mut out = [0u8; 21];
    out[0] = PREFIX;
    out[1..].copy_from_slice(&crate::eth::address::from_verifying_key(key));
    out
}

pub fn encode(addr: &Address) -> String {
    base58check_encode(addr)
}

pub fn evm_bytes(addr: &Address) -> [u8; 20] {
    let mut out = [0u8; 20];
    out.copy_from_slice(&addr[1..]);
    out
}

const B58: &[u8; 58] = b"123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

#[expect(clippy::arithmetic_side_effects, reason = "carry < 58 + 255 * 58 < 2^32")]
fn decode(input: &str) -> core::result::Result<Address, (CoreError, &'static str)> {
    let invalid = |why| (CoreError::InvalidAddress, why);
    if input.is_empty() {
        return Err(invalid("empty"));
    }
    if input.len() != 34 {
        return Err(invalid("a Tron address has 34 characters"));
    }
    if !input.bytes().all(|c| B58.contains(&c)) {
        return Err(invalid("not a Base58 address"));
    }
    if !input.starts_with('T') {
        return Err(invalid("a Tron address starts with T"));
    }
    let mut bytes = [0u8; 25];
    for c in input.bytes() {
        let mut carry = B58.iter().position(|&a| a == c).unwrap_or(0) as u32;
        for b in bytes.iter_mut().rev() {
            carry += (*b as u32) * 58;
            *b = (carry & 0xff) as u8;
            carry >>= 8;
        }
        if carry != 0 {
            return Err(invalid("not a Tron address"));
        }
    }
    if bytes[0] != PREFIX {
        return Err(invalid("not a Tron address"));
    }
    let mut addr = [0u8; 21];
    addr.copy_from_slice(&bytes[..21]);
    if sha256d(&addr)[..4] != bytes[21..] {
        return Err((CoreError::BadAddressChecksum, "checksum does not match"));
    }
    if encode(&addr) != input {
        return Err(invalid("not a Tron address"));
    }
    Ok(addr)
}

pub fn parse(input: &str) -> Result<Address> {
    decode(input).map_err(|(e, _)| e)
}

pub fn check(input: &str) -> AddressCheck {
    match decode(input) {
        Ok(addr) if addr == ZERO => AddressCheck::Invalid { reason: "zero address".to_owned() },
        Ok(addr) => AddressCheck::Valid { normalized: encode(&addr) },
        Err((CoreError::BadAddressChecksum, _)) => AddressCheck::BadChecksum,
        Err((_, why)) => AddressCheck::Invalid { reason: why.to_owned() },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zero_address_text() {
        assert_eq!(encode(&ZERO), "T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb");
        assert_eq!(
            check("T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb"),
            AddressCheck::Invalid { reason: "zero address".into() }
        );
    }

    #[test]
    fn usdt_contract_round_trip() {
        let a = parse("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t").unwrap();
        assert_eq!(hex::encode(a), "41a614f803b6fd780986a42c78ec9c7f77e6ded13c");
        assert_eq!(encode(&a), "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t");
    }
}
