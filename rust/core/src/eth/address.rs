use k256::ecdsa::VerifyingKey;

use crate::codec::hex_lower;
use crate::error::{CoreError, Result};
use crate::keccak::keccak256;

pub fn from_verifying_key(key: &VerifyingKey) -> [u8; 20] {
    let point = key.to_sec1_point(false);
    let hash = keccak256(&point.as_bytes()[1..]);
    let mut out = [0u8; 20];
    out.copy_from_slice(&hash[12..]);
    out
}

pub fn to_checksum(addr: &[u8; 20]) -> String {
    let lower = hex_lower(addr);
    let hash = keccak256(lower.as_bytes());
    let mut out = String::with_capacity(42);
    out.push_str("0x");
    for (i, c) in lower.chars().enumerate() {
        let nibble = (hash[i / 2] >> if i % 2 == 0 { 4 } else { 0 }) & 0x0f;
        out.push(if c.is_ascii_alphabetic() && nibble >= 8 { c.to_ascii_uppercase() } else { c });
    }
    out
}

pub fn parse(input: &str) -> Result<[u8; 20]> {
    let hex = input.strip_prefix("0x").ok_or(CoreError::InvalidAddress)?;
    if hex.len() != 40 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(CoreError::InvalidAddress);
    }
    let mut addr = [0u8; 20];
    for (i, pair) in hex.as_bytes().chunks(2).enumerate() {
        addr[i] = (nibble(pair[0]) << 4) | nibble(pair[1]);
    }
    let has_lower = hex.bytes().any(|b| b.is_ascii_lowercase());
    let has_upper = hex.bytes().any(|b| b.is_ascii_uppercase());
    if has_lower && has_upper && to_checksum(&addr)[2..] != *hex {
        return Err(CoreError::BadAddressChecksum);
    }
    Ok(addr)
}

pub fn invalid_reason(input: &str) -> &'static str {
    match input.strip_prefix("0x") {
        None => "missing 0x prefix",
        Some(hex) if !hex.bytes().all(|b| b.is_ascii_hexdigit()) => "not hexadecimal",
        Some(hex) if hex.len() != 40 => "wrong length",
        Some(_) => "invalid address",
    }
}

fn nibble(c: u8) -> u8 {
    match c {
        b'0'..=b'9' => c - b'0',
        b'a'..=b'f' => c - b'a' + 10,
        _ => c - b'A' + 10,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const EIP55: [&str; 8] = [
        "0x52908400098527886E0F7030069857D2E4169EE7",
        "0x8617E340B3D01FA5F11F306F4090FD50E238070D",
        "0xde709f2102306220921060314715629080e2fb77",
        "0x27b1fdb04752bbc536007a920d24acb045561c26",
        "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
        "0xfB6916095ca1df60bB79Ce92cE3Ea74c37c5d359",
        "0xdbF03B407c01E7cD3CBea99509d93f8DDDC8C6FB",
        "0xD1220A0cf47c7B9Be7A2E6BA89F429762e7b9aDb",
    ];

    #[test]
    fn eip55_spec_examples_encode() {
        for want in EIP55 {
            let addr = parse(want).unwrap();
            assert_eq!(to_checksum(&addr), want);
        }
    }

    #[test]
    fn accepts_all_lower_and_all_upper() {
        for want in EIP55 {
            let lower = format!("0x{}", want[2..].to_lowercase());
            let upper = format!("0x{}", want[2..].to_uppercase());
            assert_eq!(to_checksum(&parse(&lower).unwrap()), want);
            assert_eq!(to_checksum(&parse(&upper).unwrap()), want);
        }
        assert_eq!(parse("  0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed\n").unwrap_err(), CoreError::InvalidAddress);
    }

    #[test]
    fn rejects_mixed_case_with_bad_checksum() {
        for good in &EIP55[4..] {
            let pos = good[2..].find(|c: char| c.is_ascii_alphabetic()).unwrap() + 2;
            let mut bad: Vec<char> = good.chars().collect();
            bad[pos] = if bad[pos].is_ascii_uppercase() {
                bad[pos].to_ascii_lowercase()
            } else {
                bad[pos].to_ascii_uppercase()
            };
            let bad: String = bad.into_iter().collect();
            assert_eq!(parse(&bad).unwrap_err(), CoreError::BadAddressChecksum, "{bad}");
        }
    }

    #[test]
    fn rejects_malformed() {
        for s in [
            "",
            "5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
            "0X5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
            "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAe",
            "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed00",
            "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAeg",
            "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq",
            " 0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
            "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed ",
            "0x5aAeb6053F3E94C9b9A0 9f33669435E7Ef1BeAed",
            "\u{200B}0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
            "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed\u{FEFF}",
            "0x\u{FF15}aAeb6053F3E94C9b9A09f33669435E7Ef1BeAe",
        ] {
            assert_eq!(parse(s).unwrap_err(), CoreError::InvalidAddress, "{s:?}");
        }
        assert_eq!(invalid_reason("abc"), "missing 0x prefix");
        assert_eq!(invalid_reason("0x12"), "wrong length");
        assert_eq!(invalid_reason("0xzz"), "not hexadecimal");
        assert_eq!(invalid_reason(" 0x12"), "missing 0x prefix");
    }
}
