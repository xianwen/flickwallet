use k256::ecdsa::SigningKey;

use super::rlp;
use super::u256::U256;
use crate::chain::SignedTx;
use crate::error::{CoreError, Result};
use crate::keccak::keccak256;

pub const TX_TYPE: u8 = 0x02;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Eip1559Tx {
    pub chain_id: u64,
    pub nonce: u64,
    pub max_priority_fee_per_gas: U256,
    pub max_fee_per_gas: U256,
    pub gas_limit: u64,
    pub to: [u8; 20],
    pub value: U256,
    pub data: Vec<u8>,
}

impl Eip1559Tx {
    fn fields(&self, out: &mut Vec<u8>) {
        #[cfg(test)]
        let faulty = fault::apply(self);
        #[cfg(test)]
        let this = faulty.as_ref().unwrap_or(self);
        #[cfg(not(test))]
        let this = self;
        rlp::u64(this.chain_id, out);
        rlp::u64(this.nonce, out);
        rlp::uint(&this.max_priority_fee_per_gas, out);
        rlp::uint(&this.max_fee_per_gas, out);
        rlp::u64(this.gas_limit, out);
        rlp::bytes(&this.to, out);
        rlp::uint(&this.value, out);
        rlp::bytes(&this.data, out);
        rlp::list(&[], out);
    }

    fn envelope(payload: &[u8]) -> Vec<u8> {
        let mut out = vec![TX_TYPE];
        rlp::list(payload, &mut out);
        out
    }

    pub fn unsigned_bytes(&self) -> Vec<u8> {
        let mut payload = Vec::new();
        self.fields(&mut payload);
        Self::envelope(&payload)
    }

    pub fn signing_hash(&self) -> [u8; 32] {
        keccak256(&self.unsigned_bytes())
    }

    pub fn sign(&self, key: &SigningKey) -> Result<SignedTx> {
        let (sig, recid) = key.sign_prehash_recoverable(&self.signing_hash());
        if sig.normalize_s() != sig {
            return Err(CoreError::Internal);
        }
        let sig_bytes = sig.to_bytes();
        let (r, s) = sig_bytes.split_at(32);
        let mut payload = Vec::new();
        self.fields(&mut payload);
        rlp::u64(recid.is_y_odd() as u64, &mut payload);
        rlp::uint(r, &mut payload);
        rlp::uint(s, &mut payload);
        let raw = Self::envelope(&payload);
        let hash = format!("0x{}", crate::codec::hex_lower(&keccak256(&raw)));
        Ok(SignedTx { hash, raw })
    }
}

#[cfg(test)]
pub(crate) mod fault {
    use std::cell::Cell;

    use super::Eip1559Tx;

    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub(crate) enum Field {
        To,
        Value,
        Data,
        Nonce,
        ChainId,
    }

    thread_local! {
        static FAULT: Cell<Option<Field>> = const { Cell::new(None) };
    }

    pub(crate) fn set(field: Field) -> Guard {
        FAULT.with(|f| f.set(Some(field)));
        Guard
    }

    pub(crate) struct Guard;

    impl Drop for Guard {
        fn drop(&mut self) {
            FAULT.with(|f| f.set(None));
        }
    }

    pub(super) fn apply(tx: &Eip1559Tx) -> Option<Eip1559Tx> {
        let field = FAULT.with(Cell::get)?;
        let mut bad = tx.clone();
        match field {
            Field::To => bad.to[19] ^= 1,
            Field::Value => bad.value[31] ^= 1,
            Field::Data => bad.data.push(0),
            Field::Nonce => bad.nonce += 1,
            Field::ChainId => bad.chain_id += 1,
        }
        Some(bad)
    }
}
