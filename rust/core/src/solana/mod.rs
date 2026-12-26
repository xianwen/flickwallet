#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn solana_keys() {
        let s = crate::mnemonic::seed_from_entropy(&[0; 16], "").unwrap();
        let a = Solana::account_pub(&s, Network::Testnet, 0).unwrap();
        assert_eq!(base58_encode(&a), "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk");
        assert_ne!(a, Solana::account_pub(&s, Network::Mainnet, 1).unwrap());
        assert!(Solana::account_pub(&s, Network::Mainnet, 1 << 31).is_err());
        for bad in ["0", "1111", &"1".repeat(45)] {
            assert!(key(bad).is_err())
        }
        for network in [Network::Mainnet, Network::Testnet] {
            for mint in known_tokens(network) {
                assert_eq!(token_decimals(network, mint), Some(6));
                let off_curve = base58_encode(&ata(&a, &key(mint).unwrap()).unwrap());
                assert!(matches!(Solana::validate_address(network, &off_curve),
                    AddressCheck::Invalid { reason } if reason == "not a wallet"));
            }
            assert_eq!(token_decimals(network, TOKEN), None);
        }
        let m = known_tokens(Network::Mainnet);
        assert_ne!(ata(&a, &key(m[0]).unwrap()).unwrap(), ata(&a, &key(m[1]).unwrap()).unwrap());
    }
}

use crate::chain::{AddressCheck, ChainId, ChainKeys, Network};
use crate::codec::{base58_decode, base58_encode};
use crate::error::{CoreError, Result};
use crate::{hd, mnemonic::Seed, slip10};
use ed25519_dalek::VerifyingKey;
use sha2::{Digest, Sha256};

pub struct Solana;
pub type Key = [u8; 32];
const TOKEN: &str = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
const ASSOCIATED: &str = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL";

fn tokens(network: Network) -> [(&'static str, u8); 2] {
    match network {
        Network::Mainnet => {
            [("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v", 6), ("Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB", 6)]
        }
        Network::Testnet => {
            [("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU", 6), ("H9ERDhrU8KDeXkMna2Lw6hYJT3LSyhvypiktDc6zmoeJ", 6)]
        }
    }
}
pub fn known_tokens(network: Network) -> [&'static str; 2] {
    tokens(network).map(|(mint, _)| mint)
}

fn token_decimals(network: Network, mint: &str) -> Option<u8> {
    tokens(network).into_iter().find(|(m, _)| *m == mint).map(|(_, decimals)| decimals)
}

pub fn key(input: &str) -> Result<Key> {
    if !(32..=44).contains(&input.len()) {
        return Err(CoreError::InvalidAddress);
    }
    base58_decode(input)?.try_into().map_err(|_| CoreError::InvalidAddress)
}
fn wallet(input: &str) -> Result<Key> {
    let k = key(input)?;
    let v = VerifyingKey::from_bytes(&k).map_err(|_| CoreError::InvalidAddress)?;
    if v.is_weak() {
        return Err(CoreError::InvalidAddress);
    }
    Ok(k)
}

pub fn ata(owner: &Key, mint: &Key) -> Result<Key> {
    let program = key(ASSOCIATED)?;
    let token = key(TOKEN)?;
    for bump in (0..=255u8).rev() {
        let p: Key = Sha256::new()
            .chain_update(owner)
            .chain_update(token)
            .chain_update(mint)
            .chain_update([bump])
            .chain_update(program)
            .chain_update(b"ProgramDerivedAddress")
            .finalize()
            .into();
        if VerifyingKey::from_bytes(&p).is_err() {
            return Ok(p);
        }
    }
    Err(CoreError::InvalidAddress)
}
impl ChainKeys for Solana {
    const ID: ChainId = ChainId::Solana;
    type AccountPub = Key;
    fn account_path(_: Network, i: u32) -> String {
        format!("m/44'/501'/{i}'/0'")
    }
    fn account_pub(seed: &Seed, n: Network, i: u32) -> Result<Key> {
        hd::check_index(i)?;
        Ok(slip10::derive(seed.as_bytes(), &Self::account_path(n, i))?.public_key())
    }
    fn receive_address(_: Network, a: &Key) -> Result<String> {
        Ok(base58_encode(a))
    }
    fn validate_address(_: Network, input: &str) -> AddressCheck {
        match wallet(input) {
            Ok(_) => AddressCheck::Valid { normalized: input.into() },
            Err(_) if key(input).is_ok() => AddressCheck::Invalid { reason: "not a wallet".into() },
            Err(_) => AddressCheck::Invalid { reason: "Invalid Solana wallet".into() },
        }
    }
}

mod message;
pub use message::{SolanaPlan, message};
