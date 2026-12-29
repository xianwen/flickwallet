use hmac::{Hmac, KeyInit, Mac};
use k256::ecdsa::SigningKey;
use k256::elliptic_curve::ff::PrimeField;
use k256::{FieldBytes, Scalar};
use sha2::Sha512;
use zeroize::Zeroizing;

use crate::error::{CoreError, Result};
use crate::mnemonic::Seed;

type HmacSha512 = Hmac<Sha512>;

pub const HARDENED: u32 = 0x8000_0000;

pub(crate) fn check_index(account: u32) -> Result<()> {
    if account >= HARDENED {
        return Err(crate::error::encoding("account index must be below 2^31"));
    }
    Ok(())
}

pub struct ExtendedKey {
    key: Zeroizing<[u8; 32]>,
    chain: Zeroizing<[u8; 32]>,
}

impl ExtendedKey {
    pub fn private_key(&self) -> &[u8; 32] {
        &self.key
    }

    pub fn chain_code(&self) -> &[u8; 32] {
        &self.chain
    }

    pub fn signing_key(&self) -> Result<SigningKey> {
        SigningKey::from_slice(&self.key[..]).map_err(|_| CoreError::Internal)
    }
}

pub(crate) fn hmac512(key: &[u8], parts: &[&[u8]]) -> Result<Zeroizing<[u8; 64]>> {
    let mut mac = <HmacSha512 as KeyInit>::new_from_slice(key).map_err(|_| CoreError::Internal)?;
    for p in parts {
        mac.update(p);
    }
    let mut out = Zeroizing::new([0u8; 64]);
    out.copy_from_slice(&mac.finalize().into_bytes());
    Ok(out)
}

pub(crate) fn split(i: &[u8; 64]) -> (Zeroizing<[u8; 32]>, Zeroizing<[u8; 32]>) {
    let mut l = Zeroizing::new([0u8; 32]);
    let mut r = Zeroizing::new([0u8; 32]);
    l.copy_from_slice(&i[..32]);
    r.copy_from_slice(&i[32..]);
    (l, r)
}

fn scalar(bytes: &[u8; 32]) -> Option<Scalar> {
    let s: Option<Scalar> = Scalar::from_repr(FieldBytes::from(*bytes)).into();
    s.filter(|s| !bool::from(s.is_zero()))
}

pub fn master(seed: &[u8]) -> Result<ExtendedKey> {
    let i = hmac512(b"Bitcoin seed", &[seed])?;
    let (key, chain) = split(&i);
    scalar(&key).ok_or(CoreError::Internal)?;
    Ok(ExtendedKey { key, chain })
}

#[expect(clippy::arithmetic_side_effects, reason = "scalar addition mod n: cannot overflow")]
pub fn child(parent: &ExtendedKey, index: u32) -> Result<ExtendedKey> {
    let i = if index >= HARDENED {
        hmac512(&parent.chain[..], &[&[0u8], &parent.key[..], &index.to_be_bytes()])?
    } else {
        let point = parent.signing_key()?.verifying_key().to_sec1_point(true);
        hmac512(&parent.chain[..], &[point.as_bytes(), &index.to_be_bytes()])?
    };
    let (il, chain) = split(&i);
    let tweak = scalar(&il).ok_or(CoreError::Internal)?;
    let k_par = scalar(&parent.key).ok_or(CoreError::Internal)?;
    let k = tweak + k_par;
    if bool::from(k.is_zero()) {
        return Err(CoreError::Internal);
    }
    let mut key = Zeroizing::new([0u8; 32]);
    key.copy_from_slice(&k.to_repr());
    Ok(ExtendedKey { key, chain })
}

pub fn parse_path(path: &str) -> Result<Vec<u32>> {
    let mut parts = path.split('/');
    if parts.next() != Some("m") {
        return Err(crate::error::encoding("path must start with m"));
    }
    parts
        .map(|p| {
            let (num, hardened) = match p.strip_suffix('\'').or_else(|| p.strip_suffix('h')) {
                Some(n) => (n, true),
                None => (p, false),
            };
            if num.is_empty() || !num.bytes().all(|b| b.is_ascii_digit()) || (num.len() > 1 && num.starts_with('0')) {
                return Err(crate::error::encoding("bad path component"));
            }
            let n: u32 = num.parse().map_err(|_| crate::error::encoding("bad path component"))?;
            if n >= HARDENED {
                return Err(crate::error::encoding("path index too large"));
            }
            Ok(if hardened { n | HARDENED } else { n })
        })
        .collect()
}

pub fn derive(seed: &[u8], path: &str) -> Result<ExtendedKey> {
    let mut key = master(seed)?;
    for index in parse_path(path)? {
        key = child(&key, index)?;
    }
    Ok(key)
}

pub fn derive_signing_key(seed: &Seed, path: &str) -> Result<SigningKey> {
    derive(seed.as_bytes(), path)?.signing_key()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_path_takes_one_spelling_per_index() {
        assert_eq!(parse_path("m").unwrap(), Vec::<u32>::new());
        assert_eq!(parse_path("m/44'/0h/0/10").unwrap(), vec![44 | HARDENED, HARDENED, 0, 10]);
        assert_eq!(parse_path("m/2147483647'").unwrap(), vec![u32::MAX]);
        for bad in ["", "M/0", "m/", "m/+44'", "m/044'", "m/00", "m/-1", "m/ 1", "m/1''", "m/'", "m/2147483648", "m/0x1"] {
            assert!(parse_path(bad).is_err(), "{bad:?} must be refused");
        }
    }
}
