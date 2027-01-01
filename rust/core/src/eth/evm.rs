use crate::chain::Network;
use crate::codec::hex_array;

use super::{
    MAINNET_CHAIN_ID, MAX_FEE_PER_GAS_WEI, MAX_GAS_LIMIT, MAX_PRIORITY_FEE_WEI, MIN_GAS_LIMIT, SEPOLIA_CHAIN_ID,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EvmChain {
    Ethereum,
}

#[derive(Debug, PartialEq, Eq)]
pub struct EvmParams {
    pub chain: EvmChain,
    pub network: Network,
    pub chain_id: u64,
    pub coin_type: u32,
    pub tokens: &'static [[u8; 20]],
    pub min_gas_limit: u64,
    pub max_gas_limit: u64,
    pub max_priority_fee_wei: u64,
    pub max_fee_per_gas_wei: u64,
}

impl EvmParams {
    pub fn is_token(&self, contract: &[u8; 20]) -> bool {
        self.tokens.contains(contract)
    }

    pub fn account_path(&self, account: u32) -> String {
        format!("m/44'/{}'/0'/0/{account}", self.coin_type)
    }
}

const ETHEREUM_USDC: [u8; 20] = hex_array(b"a0b86991c6218b36c1d19d4a2e9eb0ce3606eb48");
const ETHEREUM_USDT: [u8; 20] = hex_array(b"dac17f958d2ee523a2206206994597c13d831ec7");
const SEPOLIA_USDC: [u8; 20] = hex_array(b"1c7d4b196cb0c7b01d743fbc6116a902379c7238");

const fn ethereum(network: Network, chain_id: u64, tokens: &'static [[u8; 20]]) -> EvmParams {
    EvmParams {
        chain: EvmChain::Ethereum,
        network,
        chain_id,
        coin_type: 60,
        tokens,
        min_gas_limit: MIN_GAS_LIMIT,
        max_gas_limit: MAX_GAS_LIMIT,
        max_priority_fee_wei: MAX_PRIORITY_FEE_WEI,
        max_fee_per_gas_wei: MAX_FEE_PER_GAS_WEI,
    }
}

static ETHEREUM_MAINNET: EvmParams = ethereum(Network::Mainnet, MAINNET_CHAIN_ID, &[ETHEREUM_USDC, ETHEREUM_USDT]);
static ETHEREUM_SEPOLIA: EvmParams = ethereum(Network::Testnet, SEPOLIA_CHAIN_ID, &[SEPOLIA_USDC]);

pub static ALL: [&EvmParams; 2] = [&ETHEREUM_MAINNET, &ETHEREUM_SEPOLIA];

pub fn params(chain: EvmChain, network: Network) -> &'static EvmParams {
    match (chain, network) {
        (EvmChain::Ethereum, Network::Mainnet) => &ETHEREUM_MAINNET,
        (EvmChain::Ethereum, Network::Testnet) => &ETHEREUM_SEPOLIA,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn params_finds_its_own_row() {
        for p in ALL {
            assert!(std::ptr::eq(params(p.chain, p.network), p));
        }
    }

    #[test]
    fn chain_ids_are_distinct() {
        let mut ids: Vec<u64> = ALL.iter().map(|p| p.chain_id).collect();
        ids.sort_unstable();
        ids.dedup();
        assert_eq!(ids.len(), ALL.len());
    }
}
