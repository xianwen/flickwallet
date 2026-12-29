use ripemd::Ripemd160;
use sha2::{Digest, Sha256};

use crate::error::{Result, encoding};

pub fn hash160(data: &[u8]) -> [u8; 20] {
    let mut out = [0u8; 20];
    out.copy_from_slice(&Ripemd160::digest(Sha256::digest(data)));
    out
}

const CHARSET: &[u8; 32] = b"qpzry9x8gf2tvdw0s3jn54khce6mua7l";
const BECH32_CONST: u32 = 1;
const BECH32M_CONST: u32 = 0x2bc8_30a3;

fn polymod(values: &[u8]) -> u32 {
    const G: [u32; 5] = [0x3b6a_57b2, 0x2650_8e6d, 0x1ea1_19fa, 0x3d42_33dd, 0x2a14_62b3];
    let mut chk = 1u32;
    for &v in values {
        let top = chk >> 25;
        chk = ((chk & 0x01ff_ffff) << 5) ^ v as u32;
        for (i, g) in G.iter().enumerate() {
            if (top >> i) & 1 == 1 {
                chk ^= g;
            }
        }
    }
    chk
}

fn hrp_expand(hrp: &str) -> Vec<u8> {
    let mut v: Vec<u8> = hrp.bytes().map(|c| c >> 5).collect();
    v.push(0);
    v.extend(hrp.bytes().map(|c| c & 31));
    v
}

#[expect(clippy::arithmetic_side_effects, reason = "bits stays below 13; capacity from a slice length")]
fn to_base32(data: &[u8]) -> Vec<u8> {
    let (mut acc, mut bits) = (0u32, 0u32);
    let mut out = Vec::with_capacity(data.len() / 5 * 8 + 8);
    for &v in data {
        acc = (acc << 8) | u32::from(v);
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            out.push(((acc >> bits) & 31) as u8);
        }
    }
    if bits > 0 {
        out.push(((acc << (5 - bits)) & 31) as u8);
    }
    out
}

#[expect(
    clippy::arithmetic_side_effects,
    reason = "bits stays below 13 and is below 8 after the loop; capacity from a slice length"
)]
fn from_base32(data: &[u8]) -> Option<Vec<u8>> {
    let (mut acc, mut bits) = (0u32, 0u32);
    let mut out = Vec::with_capacity(data.len() / 8 * 5 + 5);
    for &v in data {
        if v > 31 {
            return None;
        }
        acc = (acc << 5) | u32::from(v);
        bits += 5;
        while bits >= 8 {
            bits -= 8;
            out.push(((acc >> bits) & 0xff) as u8);
        }
    }
    if bits >= 5 || ((acc << (8 - bits)) & 0xff) != 0 {
        return None;
    }
    Some(out)
}

#[expect(clippy::indexing_slicing, reason = "d & 31 is below 32, the table's length")]
fn charset(d: u8) -> char {
    CHARSET[usize::from(d & 31)] as char
}

#[expect(
    clippy::arithmetic_side_effects,
    reason = "hrp is a 2-byte constant and the program at most 40 bytes; 5 * (5 - i) for i in 0..6"
)]
pub fn segwit_encode(hrp: &str, version: u8, program: &[u8]) -> String {
    let mut data = vec![version];
    data.extend(to_base32(program));
    let mut values = hrp_expand(hrp);
    values.extend(&data);
    values.extend([0u8; 6]);
    let constant = if version == 0 { BECH32_CONST } else { BECH32M_CONST };
    let m = polymod(&values) ^ constant;
    let mut s = String::with_capacity(hrp.len() + 1 + data.len() + 6);
    s.push_str(hrp);
    s.push('1');
    s.extend(data.iter().map(|&d| charset(d)));
    s.extend((0..6).map(|i| charset(((m >> (5 * (5 - i))) & 31) as u8)));
    s
}

pub fn segwit_decode(hrp: &str, s: &str) -> Result<(u8, Vec<u8>)> {
    if s.len() > 90 || (s.chars().any(|c| c.is_ascii_lowercase()) && s.chars().any(|c| c.is_ascii_uppercase())) {
        return Err(encoding("bad bech32 case or length"));
    }
    let s = s.to_ascii_lowercase();
    let (prefix, chars) = s.rsplit_once('1').ok_or_else(|| encoding("no bech32 separator"))?;
    if prefix != hrp || chars.len() < 7 {
        return Err(encoding("wrong bech32 prefix"));
    }
    let data: Vec<u8> = chars
        .bytes()
        .map(|c| CHARSET.iter().position(|&a| a == c).map(|p| p as u8))
        .collect::<Option<_>>()
        .ok_or_else(|| encoding("bad bech32 character"))?;
    let mut values = hrp_expand(hrp);
    values.extend(&data);
    let check = polymod(&values);
    let (&version, rest) = data.split_first().ok_or_else(|| encoding("wrong bech32 prefix"))?;
    let (program, _checksum) = rest.split_last_chunk::<6>().ok_or_else(|| encoding("wrong bech32 prefix"))?;
    let expected = if version == 0 { BECH32_CONST } else { BECH32M_CONST };
    if check != expected {
        return Err(encoding("bech32 checksum"));
    }
    if version > 16 {
        return Err(encoding("bad witness version"));
    }
    let program = from_base32(program).ok_or_else(|| encoding("bad bech32 padding"))?;
    if program.len() < 2 || program.len() > 40 || (version == 0 && program.len() != 20 && program.len() != 32) {
        return Err(encoding("bad witness program length"));
    }
    Ok((version, program))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bip173_and_bip350_vectors() {
        let (v, p) = segwit_decode("bc", "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4").unwrap();
        assert_eq!((v, hex::encode(&p)), (0, "751e76e8199196d454941c45d1b3a323f1433bd6".to_owned()));
        assert_eq!(segwit_encode("bc", 0, &p), "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4");
        let (v, p) = segwit_decode("tb", "tb1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3q0sl5k7").unwrap();
        assert_eq!(v, 0);
        assert_eq!(hex::encode(&p), "1863143c14c5166804bd19203356da136c985678cd4d27a1b8c6329604903262");
        let taproot = "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0";
        let (v, p) = segwit_decode("bc", taproot).unwrap();
        assert_eq!(v, 1);
        assert_eq!(segwit_encode("bc", 1, &p), taproot);
        assert!(
            segwit_decode("bc", "bc1pw508d6qejxtdg4y5r3zarvary0c5xw7kw508d6qejxtdg4y5r3zarvary0c5xw7k7grplx").is_err()
        );
        assert!(segwit_decode("bc", "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t5").is_err());
        assert!(segwit_decode("bc", "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx").is_err());
        assert!(segwit_decode("bc", "bc1QW508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4").is_err());
    }
}
