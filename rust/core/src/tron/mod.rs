pub mod address;
pub mod proto;
pub mod tx;
pub mod verify;

pub use tx::TronPlan;

use crate::chain::{AddressCheck, ChainId, ChainKeys, ChainSigner, Network, Signed};
use crate::codec::hex_array;
use crate::error::{CoreError, Result};
use crate::hd::{check_index, derive_signing_key};
use crate::mnemonic::Seed;

pub const MAX_FEE_LIMIT_SUN: u64 = 100_000_000;
pub const MAX_VALIDITY_MS: u64 = 86_400_000;

const MAINNET_USDT: address::Address = hex_array(b"41a614f803b6fd780986a42c78ec9c7f77e6ded13c");
const NILE_USDT: address::Address = hex_array(b"41eca9bc828a3005b9a3b909f2cc5c2a54794de05f");

pub fn known_tokens(network: Network) -> &'static [address::Address] {
    match network {
        Network::Mainnet => &[MAINNET_USDT],
        Network::Testnet => &[NILE_USDT],
    }
}

pub struct Tron;

impl ChainKeys for Tron {
    const ID: ChainId = ChainId::Tron;
    type AccountPub = address::Address;

    fn account_path(_network: Network, account: u32) -> String {
        format!("m/44'/195'/0'/0/{account}")
    }

    fn account_pub(seed: &Seed, network: Network, account: u32) -> Result<address::Address> {
        check_index(account)?;
        let key = derive_signing_key(seed, &Self::account_path(network, account))?;
        Ok(address::from_verifying_key(key.verifying_key()))
    }

    fn receive_address(_network: Network, account: &address::Address) -> Result<String> {
        if account[0] != address::PREFIX {
            return Err(CoreError::InvalidAddress);
        }
        Ok(address::encode(account))
    }

    fn validate_address(_network: Network, input: &str) -> AddressCheck {
        address::check(input)
    }
}

impl ChainSigner for Tron {
    type Plan = TronPlan;

    fn check_plan(network: Network, plan: &TronPlan) -> Result<()> {
        tx::parse_plan(network, plan).map(|_| ())
    }

    fn sign(seed: &Seed, network: Network, account: u32, plan: &TronPlan) -> Result<Signed> {
        check_index(account)?;
        let parsed = tx::parse_plan(network, plan)?;
        let key = derive_signing_key(seed, &Self::account_path(network, account))?;
        if address::from_verifying_key(key.verifying_key()) != parsed.from {
            return Err(CoreError::SignedTxMismatch { field: "from".to_owned() });
        }
        let (id, raw) = tx::sign(&parsed, &key)?;
        verify::verify_signed(network, plan, &id, &raw)?;
        Ok(Signed { id, raw })
    }

    fn verify(network: Network, plan: &TronPlan, id: &str, raw: &[u8]) -> Result<()> {
        verify::verify_signed(network, plan, id, raw)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn token_list_per_network() {
        let names = |n| known_tokens(n).iter().map(address::encode).collect::<Vec<_>>();
        assert_eq!(names(Network::Mainnet), ["TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"]);
        assert_eq!(names(Network::Testnet), ["TXYZopYRdj2D9XRtbG411XZZ3kM5VkAeBf"]);
    }

    #[test]
    fn sign_refuses_bytes_from_a_faulty_encoder() {
        use tx::fault::{self, Field};
        let entropy = crate::mnemonic::phrase_to_entropy(
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
        )
        .unwrap();
        let seed = crate::mnemonic::seed_from_entropy(&entropy, "").unwrap();
        let from = address::encode(&Tron::account_pub(&seed, Network::Mainnet, 0).unwrap());
        let plan = |token: Option<&str>| TronPlan {
            from: from.clone(),
            to: "TWer2Ygk5TEheHp3TPuYeqxmB6SsGZmaL6".into(),
            amount: 2_500_000,
            token: token.map(Into::into),
            fee_limit_sun: if token.is_some() { 30_000_000 } else { 0 },
            ref_block_num: 0x3a8b1c,
            ref_block_id: "00000000003a8b1c0123456789abcdeffedcba98765432100011223344556677".into(),
            timestamp_ms: 1_765_459_200_000,
            expiration_ms: 1_765_459_260_000,
        };
        let trx = plan(None);
        let usdt = plan(Some("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"));
        let cases = [
            (&trx, Field::To, "to"),
            (&trx, Field::Amount, "amount"),
            (&trx, Field::Expiration, "expiration"),
            (&usdt, Field::To, "to"),
            (&usdt, Field::Amount, "amount"),
            (&usdt, Field::Token, "token"),
            (&usdt, Field::FeeLimit, "fee_limit"),
        ];
        for (p, field, name) in cases {
            let good = Tron::sign(&seed, Network::Mainnet, 0, p).unwrap();
            {
                let _guard = fault::set(field);
                assert_eq!(
                    Tron::sign(&seed, Network::Mainnet, 0, p),
                    Err(CoreError::SignedTxMismatch { field: name.to_owned() }),
                    "{field:?}"
                );
            }
            assert_eq!(Tron::sign(&seed, Network::Mainnet, 0, p).unwrap(), good);
        }
    }
}
