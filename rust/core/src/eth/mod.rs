pub mod abi;
pub mod address;
pub mod evm;
pub mod rlp;
pub mod tx;
pub mod u256;
pub mod verify;

use k256::ecdsa::SigningKey;

use crate::chain::{AddressCheck, ChainId, ChainKeys, ChainSigner, DerivedAccount, Network, Signed, SignedTx};
use crate::error::{CoreError, Result};
use crate::hd::{check_index, derive_signing_key};
use crate::mnemonic::Seed;

use evm::EvmParams;
pub use evm::ethereum;

pub const MAINNET_CHAIN_ID: u64 = 1;
pub const SEPOLIA_CHAIN_ID: u64 = 11_155_111;

pub fn chain_id(network: Network) -> u64 {
    ethereum(network).chain_id
}

pub const MIN_GAS_LIMIT: u64 = 21_000;
pub const MAX_GAS_LIMIT: u64 = 500_000;
pub const MAX_PRIORITY_FEE_WEI: u64 = 100_000_000_000;
pub const MAX_FEE_PER_GAS_WEI: u64 = 1_000_000_000_000;

pub fn known_tokens(network: Network) -> &'static [[u8; 20]] {
    ethereum(network).tokens
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EthRequest {
    pub chain_id: u64,
    pub nonce: u64,
    pub max_fee_wei: String,
    pub max_priority_wei: String,
    pub gas_limit: u64,
    pub from: String,
    pub to: String,
    pub amount: String,
    pub token: Option<String>,
}

pub struct Ethereum;

impl Ethereum {
    pub fn address_of(key: &SigningKey) -> [u8; 20] {
        address::from_verifying_key(key.verifying_key())
    }

    pub fn build(network: Network, req: &EthRequest) -> Result<tx::Eip1559Tx> {
        Self::build_with(ethereum(network), req)
    }

    pub fn build_with(p: &EvmParams, req: &EthRequest) -> Result<tx::Eip1559Tx> {
        if req.chain_id != p.chain_id {
            return Err(CoreError::WrongChainId { chain_id: req.chain_id });
        }
        let max_fee = u256::parse_decimal(&req.max_fee_wei)?;
        let max_priority = u256::parse_decimal(&req.max_priority_wei)?;
        if max_fee > u256::from_u64(p.max_fee_per_gas_wei) || max_priority > u256::from_u64(p.max_priority_fee_wei) {
            return Err(CoreError::FeeTooHigh);
        }
        if max_priority > max_fee {
            return Err(crate::error::encoding("max priority fee is above max fee"));
        }
        if req.gas_limit < p.min_gas_limit {
            return Err(crate::error::encoding("gas limit is below 21000"));
        }
        if req.gas_limit > p.max_gas_limit {
            return Err(CoreError::FeeTooHigh);
        }
        let recipient = address::parse(&req.to)?;
        if recipient == [0u8; 20] {
            return Err(CoreError::ZeroAddress);
        }
        let amount = u256::parse_decimal(&req.amount)?;
        let (to, value, data) = match &req.token {
            None => (recipient, amount, Vec::new()),
            Some(token) => {
                let contract = address::parse(token)?;
                if contract == [0u8; 20] {
                    return Err(CoreError::ZeroAddress);
                }
                if !p.is_token(&contract) {
                    return Err(CoreError::UnknownToken);
                }
                (contract, [0u8; 32], abi::erc20_transfer(&recipient, &amount))
            }
        };
        if p.is_token(&recipient) {
            return Err(CoreError::RecipientIsToken);
        }
        Ok(tx::Eip1559Tx {
            chain_id: req.chain_id,
            nonce: req.nonce,
            max_priority_fee_per_gas: max_priority,
            max_fee_per_gas: max_fee,
            gas_limit: req.gas_limit,
            to,
            value,
            data,
        })
    }
}

impl Ethereum {
    pub fn derive(seed: &Seed, network: Network, account: u32) -> Result<DerivedAccount> {
        let address = Self::account_pub(seed, network, account)?;
        Ok(DerivedAccount {
            index: account,
            address: address::to_checksum(&address),
            path: Self::account_path(network, account),
        })
    }
}

impl ChainKeys for Ethereum {
    const ID: ChainId = ChainId::Eth;
    type AccountPub = [u8; 20];

    fn account_path(network: Network, account: u32) -> String {
        ethereum(network).account_path(account)
    }

    fn account_pub(seed: &Seed, network: Network, account: u32) -> Result<[u8; 20]> {
        check_index(account)?;
        Ok(Self::address_of(&derive_signing_key(seed, &Self::account_path(network, account))?))
    }

    fn receive_address(_network: Network, account: &[u8; 20]) -> Result<String> {
        Ok(address::to_checksum(account))
    }

    fn validate_address(_network: Network, input: &str) -> AddressCheck {
        match address::parse(input) {
            Ok(addr) if addr == [0u8; 20] => AddressCheck::Invalid { reason: "zero address".to_owned() },
            Ok(addr) => AddressCheck::Valid { normalized: address::to_checksum(&addr) },
            Err(CoreError::BadAddressChecksum) => AddressCheck::BadChecksum,
            Err(_) => AddressCheck::Invalid { reason: address::invalid_reason(input).to_owned() },
        }
    }
}

impl ChainSigner for Ethereum {
    type Plan = EthRequest;

    fn check_plan(network: Network, req: &EthRequest) -> Result<()> {
        Self::build(network, req).map(|_| ())
    }

    fn sign(seed: &Seed, network: Network, account: u32, req: &EthRequest) -> Result<Signed> {
        Self::sign_with(ethereum(network), seed, account, req)
    }

    fn verify(network: Network, req: &EthRequest, id: &str, raw: &[u8]) -> Result<()> {
        Self::verify_with(ethereum(network), req, id, raw)
    }
}

impl Ethereum {
    pub(crate) fn sign_with(p: &EvmParams, seed: &Seed, account: u32, req: &EthRequest) -> Result<Signed> {
        check_index(account)?;
        let unsigned = Self::build_with(p, req)?;
        let key = derive_signing_key(seed, &p.account_path(account))?;
        if address::parse(&req.from).ok() != Some(Self::address_of(&key)) {
            return Err(CoreError::SignedTxMismatch { field: "from".to_owned() });
        }
        let signed = unsigned.sign(&key)?;
        verify::verify_signed_with(p, req, &signed)?;
        Ok(Signed { id: signed.hash, raw: signed.raw })
    }

    pub(crate) fn verify_with(p: &EvmParams, req: &EthRequest, id: &str, raw: &[u8]) -> Result<()> {
        Self::build_with(p, req)?;
        verify::verify_signed_with(p, req, &SignedTx { hash: id.to_owned(), raw: raw.to_vec() })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn req(max_fee: u64, prio: u64, gas: u64) -> EthRequest {
        EthRequest {
            chain_id: 1,
            nonce: 0,
            max_fee_wei: max_fee.to_string(),
            max_priority_wei: prio.to_string(),
            gas_limit: gas,
            from: "0x9858EfFD232B4033E47d90003D41EC34EcaEda94".into(),
            to: "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed".into(),
            amount: "1".into(),
            token: None,
        }
    }

    fn build(r: &EthRequest) -> Result<tx::Eip1559Tx> {
        Ethereum::build(Network::Mainnet, r)
    }

    #[test]
    fn fee_caps_at_each_boundary() {
        assert_eq!(MAX_GAS_LIMIT, 500_000);
        assert_eq!(MAX_PRIORITY_FEE_WEI, 100_000_000_000);
        assert_eq!(MAX_FEE_PER_GAS_WEI, 1_000_000_000_000);
        let (fee, prio) = (MAX_FEE_PER_GAS_WEI, MAX_PRIORITY_FEE_WEI);
        assert!(build(&req(fee, prio, MAX_GAS_LIMIT)).is_ok());
        assert!(build(&req(fee, prio, MIN_GAS_LIMIT)).is_ok());
        assert_eq!(build(&req(fee + 1, prio, 21_000)).unwrap_err(), CoreError::FeeTooHigh);
        assert_eq!(build(&req(fee, prio + 1, 21_000)).unwrap_err(), CoreError::FeeTooHigh);
        assert_eq!(build(&req(fee, prio, 500_001)).unwrap_err(), CoreError::FeeTooHigh);
        assert!(matches!(build(&req(fee, prio, 20_999)), Err(CoreError::Encoding { .. })));
        assert!(matches!(build(&req(fee, prio, 0)), Err(CoreError::Encoding { .. })));
        assert!(matches!(build(&req(10, 11, 21_000)), Err(CoreError::Encoding { .. })));
        let mut huge = req(1, 1, 21_000);
        huge.max_fee_wei = u256::to_decimal(&[0xff; 32]);
        assert_eq!(build(&huge).unwrap_err(), CoreError::FeeTooHigh);
    }

    #[test]
    fn token_list_per_network() {
        let names = |n| known_tokens(n).iter().map(address::to_checksum).collect::<Vec<_>>();
        assert_eq!(
            names(Network::Mainnet),
            ["0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48", "0xdAC17F958D2ee523a2206206994597C13D831ec7"]
        );
        assert_eq!(names(Network::Testnet), ["0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238"]);
        let mut r = req(2, 1, 65_000);
        r.token = Some("0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238".into());
        assert_eq!(build(&r).unwrap_err(), CoreError::UnknownToken);
        r.token = Some("0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48".into());
        assert!(build(&r).is_ok());
        r.token = Some("0xdac17f958d2ee523a2206206994597c13d831ec7".into());
        assert!(build(&r).is_ok());
    }

    #[test]
    fn sign_refuses_bytes_from_a_faulty_encoder() {
        use tx::fault::{self, Field};
        let entropy =
            crate::mnemonic::phrase_to_entropy("test test test test test test test test test test test junk").unwrap();
        let seed = crate::mnemonic::seed_from_entropy(&entropy, "").unwrap();
        let from = Ethereum::derive(&seed, Network::Testnet, 0).unwrap().address;
        let sends = [
            (Network::Testnet, None),
            (Network::Testnet, Some("0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238")),
            (Network::Mainnet, None),
            (Network::Mainnet, Some("0xdAC17F958D2ee523a2206206994597C13D831ec7")),
        ];
        for (network, token) in sends {
            let mut r = req(3_000_000_000, 100_000_000, 65_000);
            r.chain_id = chain_id(network);
            r.nonce = 7;
            r.from = from.clone();
            r.amount = "1234500000000000000".into();
            r.token = token.map(Into::into);
            let good = Ethereum::sign(&seed, network, 0, &r).unwrap();
            let unsigned = Ethereum::build(network, &r).unwrap();
            let clean = unsigned.unsigned_bytes();
            for (field, name) in [
                (Field::To, "to"),
                (Field::Value, "value"),
                (Field::Data, "data"),
                (Field::Nonce, "nonce"),
                (Field::ChainId, "chain_id"),
            ] {
                let _guard = fault::set(field);
                assert_ne!(unsigned.unsigned_bytes(), clean, "{field:?}");
                assert_eq!(
                    Ethereum::sign(&seed, network, 0, &r),
                    Err(CoreError::SignedTxMismatch { field: name.to_owned() }),
                    "{network:?} {token:?} {field:?}"
                );
            }
            assert_eq!(Ethereum::sign(&seed, network, 0, &r).unwrap(), good);
        }
    }
}
