use crate::error::{Result, encoding};

pub type U256 = [u8; 32];

#[expect(
    clippy::arithmetic_side_effects,
    reason = "digits are checked ASCII digits; carry <= 10, so byte * 10 + carry <= 2,560 < 2^16"
)]
pub fn parse_decimal(s: &str) -> Result<U256> {
    if s.is_empty() || s.len() > 78 || !s.bytes().all(|b| b.is_ascii_digit()) {
        return Err(encoding("amount must be a decimal integer"));
    }
    let mut out = [0u8; 32];
    for digit in s.bytes().map(|b| b - b'0') {
        let mut carry = digit as u16;
        for byte in out.iter_mut().rev() {
            let v = (*byte as u16) * 10 + carry;
            *byte = v as u8;
            carry = v >> 8;
        }
        if carry != 0 {
            return Err(encoding("amount does not fit in 256 bits"));
        }
    }
    Ok(out)
}

#[expect(clippy::arithmetic_side_effects, reason = "rem < 10, so b'0' + rem is a digit")]
pub fn to_decimal(value: &U256) -> String {
    let mut n = *value;
    let mut digits = Vec::new();
    while n.iter().any(|&b| b != 0) {
        let mut rem = 0u16;
        for byte in n.iter_mut() {
            let v = (rem << 8) | *byte as u16;
            *byte = (v / 10) as u8;
            rem = v % 10;
        }
        digits.push(b'0' + rem as u8);
    }
    if digits.is_empty() {
        return "0".to_owned();
    }
    digits.iter().rev().map(|&d| char::from(d)).collect()
}

pub fn to_u64(value: &U256) -> Option<u64> {
    let (high, low) = value.split_last_chunk::<8>()?;
    high.iter().all(|&b| b == 0).then(|| u64::from_be_bytes(*low))
}

pub fn from_u64(v: u64) -> U256 {
    let mut out = [0u8; 32];
    out[24..].copy_from_slice(&v.to_be_bytes());
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const MAX: &str = "115792089237316195423570985008687907853269984665640564039457584007913129639935";

    #[test]
    fn round_trips() {
        for s in ["0", "1", "255", "256", "1000000", "1500000000000000000", "18446744073709551616", MAX] {
            assert_eq!(to_decimal(&parse_decimal(s).unwrap()), s);
        }
        assert_eq!(parse_decimal(MAX).unwrap(), [0xff; 32]);
        assert_eq!(parse_decimal("256").unwrap(), from_u64(256));
        assert_eq!(to_decimal(&parse_decimal("007").unwrap()), "7");
    }

    #[test]
    fn rejects_bad_input() {
        let over = "115792089237316195423570985008687907853269984665640564039457584007913129639936";
        for s in ["", "-1", "+1", "1.5", "1e18", "0x10", " 1", over] {
            assert!(parse_decimal(s).is_err(), "{s:?} should fail");
        }
    }
}
