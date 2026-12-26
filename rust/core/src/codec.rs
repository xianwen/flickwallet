use sha2::{Digest, Sha256};

use crate::error::{Result, encoding};

pub fn hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        s.push(HEX[(b >> 4) as usize] as char);
        s.push(HEX[(b & 0x0f) as usize] as char);
    }
    s
}

pub(crate) const fn hex_array<const N: usize>(s: &[u8]) -> [u8; N] {
    const fn nib(c: u8) -> u8 {
        match c {
            b'0'..=b'9' => c - b'0',
            b'a'..=b'f' => c - b'a' + 10,
            _ => panic!("not lower-case hex"),
        }
    }
    assert!(s.len() == 2 * N, "wrong hex length");
    let mut out = [0u8; N];
    let mut i = 0;
    while i < N {
        out[i] = (nib(s[2 * i]) << 4) | nib(s[2 * i + 1]);
        i += 1;
    }
    out
}

pub fn sha256d(data: &[u8]) -> [u8; 32] {
    let mut out = [0u8; 32];
    out.copy_from_slice(&Sha256::digest(Sha256::digest(data)));
    out
}

const B58: &[u8; 58] = b"123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

pub fn base58_encode(data: &[u8]) -> String {
    let zeros = data.iter().take_while(|&&b| b == 0).count();
    let mut digits: Vec<u8> = Vec::with_capacity((data.len() - zeros) * 138 / 100 + 1);
    for &byte in &data[zeros..] {
        let mut carry = byte as u32;
        for d in digits.iter_mut() {
            carry += (*d as u32) << 8;
            *d = (carry % 58) as u8;
            carry /= 58;
        }
        while carry > 0 {
            digits.push((carry % 58) as u8);
            carry /= 58;
        }
    }
    let mut s = String::with_capacity(zeros + digits.len());
    s.extend(std::iter::repeat_n('1', zeros));
    s.extend(digits.iter().rev().map(|&d| B58[d as usize] as char));
    s
}

pub fn base58_decode(s: &str) -> Result<Vec<u8>> {
    let zeros = s.bytes().take_while(|&c| c == b'1').count();
    let mut bytes: Vec<u8> = Vec::with_capacity((s.len() - zeros) * 74 / 100 + 1);
    for c in s.bytes().skip(zeros) {
        let mut carry = B58.iter().position(|&a| a == c).ok_or_else(|| encoding("bad base58 character"))? as u32;
        for b in bytes.iter_mut() {
            carry += (*b as u32) * 58;
            *b = (carry & 0xff) as u8;
            carry >>= 8;
        }
        while carry > 0 {
            bytes.push((carry & 0xff) as u8);
            carry >>= 8;
        }
    }
    let mut data = vec![0u8; zeros];
    data.extend(bytes.iter().rev());
    Ok(data)
}

pub fn base58check_encode(payload: &[u8]) -> String {
    let mut data = payload.to_vec();
    data.extend_from_slice(&sha256d(payload)[..4]);
    base58_encode(&data)
}

pub fn base58check_decode(s: &str) -> Result<Vec<u8>> {
    if s.is_empty() || s.len() > 128 {
        return Err(encoding("bad base58 length"));
    }
    let data = base58_decode(s)?;
    if data.len() < 5 {
        return Err(encoding("base58 too short"));
    }
    let (payload, check) = data.split_at(data.len() - 4);
    if sha256d(payload)[..4] != *check {
        return Err(encoding("base58 checksum"));
    }
    Ok(payload.to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hex_both_ways() {
        assert_eq!(hex_lower(&[0x00, 0x0f, 0xa0, 0xff]), "000fa0ff");
        const A: [u8; 3] = hex_array(b"00a0ff");
        assert_eq!(A, [0x00, 0xa0, 0xff]);
    }

    #[test]
    fn base58check_round_trip_and_checksum() {
        let payload = [0u8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20];
        let s = base58check_encode(&payload);
        assert!(s.starts_with('1'));
        assert_eq!(base58check_decode(&s).unwrap(), payload);
        let mut bad = s.into_bytes();
        let last = bad.len() - 1;
        bad[last] = if bad[last] == b'2' { b'3' } else { b'2' };
        assert!(base58check_decode(std::str::from_utf8(&bad).unwrap()).is_err());
        let p = base58check_decode("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa").unwrap();
        assert_eq!(hex::encode(&p), "0062e907b15cbf27d5425399ebf6f0fb50ebb88f18");
    }

    const B58_VECTORS: &[(&str, &str)] = &[
        ("", ""),
        ("61", "2g"),
        ("626262", "a3gV"),
        ("636363", "aPEr"),
        ("73696d706c792061206c6f6e6720737472696e67", "2cFupjhnEsSn59qHXstmK2ffpLv2"),
        ("00eb15231dfceb60925886b67d065299925915aeb172c06647", "1NS17iag9jJgTHD1VXjvLCEnZuQ3rJDE9L"),
        ("516b6fcd0f", "ABnLTmg"),
        ("bf4f89001e670274dd", "3SEo3LWLoPntC"),
        ("572e4794", "3EFU7m"),
        ("ecac89cad93923c02321", "EJDM8drfXA6uyA"),
        ("10c8511e", "Rt5zm"),
        ("00000000000000000000", "1111111111"),
        (
            "000111d38e5fc9071ffcd20b4a763cc9ae4f252bb4e48fd66a835e252ada93ff480d6dd43dc62a641155a5",
            "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz",
        ),
    ];

    const B58_256: &str = "1cWB5HCBdLjAuqGGReWE3R3CguuwSjw6RHn39s2yuDRTS5NsBgNiFpWgAnEx6VQi8csexkgYw3mdYrMHr8x9i7aEwP8kZ7vccXWqKDvGv3u1GxFKPuAkn8JCPPGDMf3vMMnbzm6Nh9zh1gcNsMvH3ZNLmP5fSG6DGbbi2tuwMWPthr4boWwCxf7ewSgNQeacyozhKDDQQ1qL5fQFUW52QKUZDZ5fw3KXNQJMcNTcaB723LchjeKun7MuGW5qyCBZYzA1KjofN1gYBV3NqyhQJ3Ns746GNuf9N2pQPmHz4xpnSrrfCvy6TVVz5d4PdrjeshsWQwpZsZGzvbdAdN8MKV5QsBDY";

    #[test]
    fn base58_vectors_both_ways() {
        for &(h, b) in B58_VECTORS {
            let bytes = hex::decode(h).unwrap();
            assert_eq!(base58_encode(&bytes), b, "encode {h}");
            assert_eq!(base58_decode(b).unwrap(), bytes, "decode {b}");
        }
        let all: Vec<u8> = (0..=255u8).collect();
        assert_eq!(base58_encode(&all), B58_256);
        assert_eq!(base58_decode(B58_256).unwrap(), all);
    }

    #[test]
    fn base58_keeps_leading_zeros() {
        assert_eq!(base58_encode(&[0]), "1");
        assert_eq!(base58_encode(&[0, 0, 1]), "112");
        assert_eq!(base58_decode("1").unwrap(), vec![0]);
        assert_eq!(base58_decode("112").unwrap(), vec![0, 0, 1]);
        assert_eq!(base58_encode(&[0u8; 32]), "1".repeat(32));
        assert_eq!(base58_decode(&"1".repeat(32)).unwrap(), vec![0u8; 32]);
    }

    #[test]
    fn base58_decode_is_strict() {
        for bad in ["0", "O", "I", "l", "10", "1l", " 2g", "2g ", "2 g", "2g\n", "+", "é"] {
            assert!(base58_decode(bad).is_err(), "{bad:?} must be refused");
        }
    }

    #[test]
    fn base58_round_trips_every_length_to_100() {
        for n in 0..=100usize {
            let data: Vec<u8> = (0..n).map(|i| (i * 37 + n) as u8).collect();
            assert_eq!(base58_decode(&base58_encode(&data)).unwrap(), data, "length {n}");
        }
    }
}
