pub mod address;
pub mod encoding;
pub mod tx;
pub mod xpub;

use crate::chain::{AddressCheck, ChainId, ChainKeys, ChainSigner, Network, Signed};
use crate::error::{CoreError, Result};
use crate::hd;
use crate::mnemonic::Seed;
use address::Address;
use xpub::AccountPub;

pub fn address_at(network: Network, account_xpub: &str, change: u32, index: u32) -> Result<String> {
    let acct = AccountPub::parse(network, account_xpub)?;
    Ok(address::p2wpkh(network, &acct.pubkey(change, index)?))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SendPlan {
    pub account_xpub: String,
    pub inputs: Vec<tx::Utxo>,
    pub to: String,
    pub amount: u64,
    pub fee: u64,
    pub change: u64,
    pub change_index: u32,
}

impl SendPlan {
    fn checked(&self, network: Network) -> Result<(AccountPub, Address, tx::Plan)> {
        let acct = AccountPub::parse(network, &self.account_xpub)?;
        let to = Address::parse(network, &self.to)?;
        let plan = tx::check(&self.inputs, &to, self.amount, self.fee, self.change)?;
        Ok((acct, to, plan))
    }
}

pub struct Bitcoin;

impl ChainKeys for Bitcoin {
    const ID: ChainId = ChainId::Btc;
    type AccountPub = AccountPub;

    fn account_path(network: Network, account: u32) -> String {
        xpub::account_path(network, account)
    }

    fn account_pub(seed: &Seed, network: Network, account: u32) -> Result<AccountPub> {
        AccountPub::from_seed(seed, network, account)
    }

    fn receive_address(network: Network, account: &AccountPub) -> Result<String> {
        Ok(address::p2wpkh(network, &account.pubkey(0, 0)?))
    }

    fn stored_pub(account: &AccountPub) -> Option<String> {
        Some(account.encode())
    }

    fn validate_address(network: Network, input: &str) -> AddressCheck {
        address::validate(network, input)
    }
}

impl ChainSigner for Bitcoin {
    type Plan = SendPlan;

    fn check_plan(network: Network, plan: &SendPlan) -> Result<()> {
        plan.checked(network).map(|_| ())
    }

    fn sign(seed: &Seed, network: Network, account: u32, plan: &SendPlan) -> Result<Signed> {
        let (stored, to, p) = plan.checked(network)?;
        let acct = AccountPub::from_seed(seed, network, account)?;
        if stored != acct {
            return Err(CoreError::SignedTxMismatch { field: "account".to_owned() });
        }
        let coin = xpub::coin_type(network);
        let signed = tx::build_and_sign(&acct, &p, &to, plan.change_index, |c, i| {
            hd::derive(seed.as_bytes(), &format!("m/84'/{coin}'/{account}'/{c}/{i}"))?.signing_key()
        })?;
        Ok(Signed { id: signed.txid, raw: signed.raw })
    }

    fn verify(network: Network, plan: &SendPlan, id: &str, raw: &[u8]) -> Result<()> {
        let (acct, to, p) = plan.checked(network)?;
        tx::verify_signed(raw, id, &p, &to, plan.change_index, &acct)
    }
}
