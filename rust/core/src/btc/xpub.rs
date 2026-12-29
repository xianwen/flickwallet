use k256::elliptic_curve::ff::PrimeField;
use k256::elliptic_curve::sec1::ToSec1Point;
use k256::{FieldBytes, ProjectivePoint, PublicKey, Scalar};

use super::encoding::hash160;
use crate::chain::Network;
use crate::codec::{Fields, base58check_decode, base58check_encode};
use crate::error::{CoreError, Result, encoding};
use crate::hd::{self, HARDENED};
use crate::mnemonic::Seed;

const ZPUB: [u8; 4] = [0x04, 0xB2, 0x47, 0x46];
const VPUB: [u8; 4] = [0x04, 0x5F, 0x1C, 0xF6];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AccountPub {
    pub network: Network,
    pub account: u32,
    parent_fingerprint: [u8; 4],
    chain: [u8; 32],
    key: [u8; 33],
}

fn compressed(point: &ProjectivePoint) -> [u8; 33] {
    let mut out = [0u8; 33];
    out.copy_from_slice(point.to_affine().to_sec1_point(true).as_bytes());
    out
}

fn point_of(key: &[u8; 33]) -> Result<ProjectivePoint> {
    let pk = PublicKey::from_sec1_bytes(key).map_err(|_| encoding("bad public key"))?;
    Ok(pk.to_projective())
}

pub fn coin_type(network: Network) -> u32 {
    match network {
        Network::Mainnet => 0,
        Network::Testnet => 1,
    }
}

pub fn account_path(network: Network, account: u32) -> String {
    format!("m/84'/{}'/{account}'", coin_type(network))
}

impl AccountPub {
    pub fn from_seed(seed: &Seed, network: Network, account: u32) -> Result<Self> {
        if account >= HARDENED {
            return Err(encoding("account index must be below 2^31"));
        }
        let parent = hd::derive(seed.as_bytes(), &format!("m/84'/{}'", coin_type(network)))?;
        let acct = hd::child(&parent, account | HARDENED)?;
        let parent_pub = parent.signing_key()?.verifying_key().to_sec1_point(true);
        let mut parent_fingerprint = [0u8; 4];
        parent_fingerprint.copy_from_slice(&hash160(parent_pub.as_bytes())[..4]);
        let mut key = [0u8; 33];
        key.copy_from_slice(acct.signing_key()?.verifying_key().to_sec1_point(true).as_bytes());
        Ok(AccountPub { network, account, parent_fingerprint, chain: *acct.chain_code(), key })
    }

    pub fn encode(&self) -> String {
        let mut p = Vec::with_capacity(78);
        p.extend(match self.network {
            Network::Mainnet => ZPUB,
            Network::Testnet => VPUB,
        });
        p.push(3);
        p.extend(self.parent_fingerprint);
        p.extend((self.account | HARDENED).to_be_bytes());
        p.extend(self.chain);
        p.extend(self.key);
        base58check_encode(&p)
    }

    pub fn parse(network: Network, s: &str) -> Result<Self> {
        let p = base58check_decode(s.trim())?;
        let length = || encoding("extended key length");
        if p.len() != 78 {
            return Err(length());
        }
        let mut f = Fields::new(&p);
        let want = match network {
            Network::Mainnet => ZPUB,
            Network::Testnet => VPUB,
        };
        if *f.take::<4>().ok_or_else(length)? != want {
            return Err(encoding("extended key version is not this network's BIP-84 public key"));
        }
        if f.u8().ok_or_else(length)? != 3 {
            return Err(encoding("extended key is not an account key"));
        }
        let parent_fingerprint = *f.take::<4>().ok_or_else(length)?;
        let child = f.u32_be().ok_or_else(length)?;
        let account = child.checked_sub(HARDENED).ok_or_else(|| encoding("account key must be hardened"))?;
        let chain = *f.take::<32>().ok_or_else(length)?;
        let key = *f.take::<33>().ok_or_else(length)?;
        point_of(&key)?;
        Ok(AccountPub { network, account, parent_fingerprint, chain, key })
    }

    pub fn pubkey(&self, change: u32, index: u32) -> Result<[u8; 33]> {
        if change > 1 || index >= HARDENED {
            return Err(encoding("bad change or index"));
        }
        let (k1, c1) = ckd_pub(&self.key, &self.chain, change)?;
        let (k2, _) = ckd_pub(&k1, &c1, index)?;
        Ok(k2)
    }
}

#[expect(clippy::arithmetic_side_effects, reason = "elliptic-curve group arithmetic, modular: cannot overflow")]
fn ckd_pub(key: &[u8; 33], chain: &[u8; 32], index: u32) -> Result<([u8; 33], [u8; 32])> {
    use hmac::{Hmac, KeyInit, Mac};
    let mut mac = <Hmac<sha2::Sha512> as KeyInit>::new_from_slice(chain).map_err(|_| CoreError::Internal)?;
    mac.update(key);
    mac.update(&index.to_be_bytes());
    let i: [u8; 64] = mac.finalize().into_bytes().into();
    let (il, c) = hd::split(&i);
    let tweak: Option<Scalar> = Scalar::from_repr(FieldBytes::from(*il)).into();
    let tweak = tweak.ok_or(CoreError::Internal)?;
    let child = ProjectivePoint::GENERATOR * tweak + point_of(key)?;
    if child == ProjectivePoint::IDENTITY {
        return Err(CoreError::Internal);
    }
    Ok((compressed(&child), *c))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::mnemonic;

    const PHRASE: &str =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    fn seed() -> Seed {
        mnemonic::seed_from_entropy(&mnemonic::phrase_to_entropy(PHRASE).unwrap(), "").unwrap()
    }

    #[test]
    fn bip84_account_zpub_and_child_pubkeys() {
        let acct = AccountPub::from_seed(&seed(), Network::Mainnet, 0).unwrap();
        assert_eq!(
            acct.encode(),
            "zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs"
        );
        assert_eq!(
            hex::encode(acct.pubkey(0, 0).unwrap()),
            "0330d54fd0dd420a6e5f8d3624f5f3482cae350f79d5f0753bf5beef9c2d91af3c"
        );
        assert_eq!(
            hex::encode(acct.pubkey(0, 1).unwrap()),
            "03e775fd51f0dfb8cd865d9ff1cca2a158cf651fe997fdc9fee9c1d3b5e995ea77"
        );
        assert_eq!(
            hex::encode(acct.pubkey(1, 0).unwrap()),
            "03025324888e429ab8e3dbaf1f7802648b9cd01e9b418485c5fa4c1b9b5700e1a6"
        );
        let back = AccountPub::parse(Network::Mainnet, &acct.encode()).unwrap();
        assert_eq!(back, acct);
    }

    #[test]
    fn public_derivation_matches_private_derivation() {
        let s = seed();
        for account in [0u32, 1, 7] {
            let acct = AccountPub::from_seed(&s, Network::Mainnet, account).unwrap();
            for (change, index) in [(0u32, 0u32), (1, 0), (1, 5), (0, 19)] {
                let k = hd::derive(s.as_bytes(), &format!("m/84'/0'/{account}'/{change}/{index}")).unwrap();
                let want = k.signing_key().unwrap().verifying_key().to_sec1_point(true);
                assert_eq!(&acct.pubkey(change, index).unwrap()[..], want.as_bytes());
            }
        }
    }

    #[test]
    fn parse_refuses_other_networks_and_depths() {
        let main = AccountPub::from_seed(&seed(), Network::Mainnet, 0).unwrap().encode();
        assert!(AccountPub::parse(Network::Testnet, &main).is_err());
        let test = AccountPub::from_seed(&seed(), Network::Testnet, 0).unwrap().encode();
        assert!(test.starts_with("vpub"));
        assert!(AccountPub::parse(Network::Testnet, &test).is_ok());
        assert!(AccountPub::parse(Network::Mainnet, "xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V").is_err());
    }
}
