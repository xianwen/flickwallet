use crate::error::Result;
use crate::mnemonic::Seed;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ChainId {
    Eth,
    Btc,
    Tron,
    Solana,
    Bnb,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Network {
    Mainnet,
    Testnet,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DerivedAccount {
    pub index: u32,
    pub address: String,
    pub path: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum AddressCheck {
    Valid {
        normalized: String,
    },
    BadChecksum,
    Invalid {
        reason: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SignedTx {
    pub hash: String,
    pub raw: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Signed {
    pub id: String,
    pub raw: Vec<u8>,
}

pub trait ChainKeys {
    const ID: ChainId;
    type AccountPub;
    fn account_path(network: Network, account: u32) -> String;
    fn account_pub(seed: &Seed, network: Network, account: u32) -> Result<Self::AccountPub>;
    fn receive_address(network: Network, account: &Self::AccountPub) -> Result<String>;
    fn stored_pub(_account: &Self::AccountPub) -> Option<String> {
        None
    }
    fn validate_address(network: Network, input: &str) -> AddressCheck;
}

pub trait ChainSigner: ChainKeys {
    type Plan;
    fn check_plan(network: Network, plan: &Self::Plan) -> Result<()>;
    fn sign(seed: &Seed, network: Network, account: u32, plan: &Self::Plan) -> Result<Signed>;
    fn verify(network: Network, plan: &Self::Plan, id: &str, raw: &[u8]) -> Result<()>;
}
