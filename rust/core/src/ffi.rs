use std::sync::{Arc, Mutex};

use zeroize::Zeroizing;

use crate::btc::{self, Bitcoin};
use crate::chain::{AddressCheck, ChainId, ChainKeys, ChainSigner, DerivedAccount, Network, Signed};
use crate::error::{CoreError, Result};
use crate::eth::evm::{self, EvmChain};
use crate::eth::{self, EthRequest, Ethereum, abi, address, u256};
use crate::mnemonic::{self, Seed};
use crate::solana::{self, Solana, SolanaPlan};
use crate::tron::{self, Tron};

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SignPlan {
    Solana {
        plan: SolanaPlan,
    },
    Eth {
        chain_id: u64,
        nonce: u64,
        max_fee_wei: String,
        max_priority_wei: String,
        gas_limit: u64,
        from: String,
        to: String,
        amount: String,
        token: Option<String>,
    },
    Bnb {
        request: EthRequest,
    },
    Btc {
        account_xpub: String,
        inputs: Vec<BtcUtxo>,
        to: String,
        amount_sat: u64,
        fee_sat: u64,
        change_sat: u64,
        change_index: u32,
    },
    Tron {
        from: String,
        to: String,
        amount: u64,
        token: Option<String>,
        fee_limit_sun: u64,
        ref_block_num: u64,
        ref_block_id: String,
        timestamp_ms: u64,
        expiration_ms: u64,
    },
}

enum ChainPlan {
    Solana(SolanaPlan),
    Evm(EvmChain, EthRequest),
    Btc(btc::SendPlan),
    Tron(tron::TronPlan),
}

impl SignPlan {
    fn into_chain(self) -> Result<ChainPlan> {
        Ok(match self {
            SignPlan::Solana { plan } => ChainPlan::Solana(plan),
            SignPlan::Bnb { request } => ChainPlan::Evm(EvmChain::Bnb, request),
            SignPlan::Eth { chain_id, nonce, max_fee_wei, max_priority_wei, gas_limit, from, to, amount, token } => {
                ChainPlan::Evm(
                    EvmChain::Ethereum,
                    EthRequest { chain_id, nonce, max_fee_wei, max_priority_wei, gas_limit, from, to, amount, token },
                )
            }
            SignPlan::Btc { account_xpub, inputs, to, amount_sat, fee_sat, change_sat, change_index } => {
                ChainPlan::Btc(btc::SendPlan {
                    account_xpub,
                    inputs: inputs.iter().map(BtcUtxo::to_core).collect::<Result<Vec<_>>>()?,
                    to,
                    amount: amount_sat,
                    fee: fee_sat,
                    change: change_sat,
                    change_index,
                })
            }
            SignPlan::Tron {
                from,
                to,
                amount,
                token,
                fee_limit_sun,
                ref_block_num,
                ref_block_id,
                timestamp_ms,
                expiration_ms,
            } => ChainPlan::Tron(tron::TronPlan {
                from,
                to,
                amount,
                token,
                fee_limit_sun,
                ref_block_num,
                ref_block_id,
                timestamp_ms,
                expiration_ms,
            }),
        })
    }
}

#[derive(uniffi::Object)]
pub struct Wallet {
    entropy: Zeroizing<Vec<u8>>,
    seed: Mutex<Option<Seed>>,
}

impl std::fmt::Debug for Wallet {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "Wallet({} bytes)", self.entropy.len())
    }
}

impl Wallet {
    fn new(entropy: Zeroizing<Vec<u8>>) -> Result<Arc<Self>> {
        match entropy.len() {
            16 | 32 => Ok(Arc::new(Wallet { entropy, seed: Mutex::new(None) })),
            len => Err(CoreError::InvalidEntropy { len: len as u32 }),
        }
    }

    fn with_seed<T>(&self, f: impl FnOnce(&Seed) -> Result<T>) -> Result<T> {
        let mut guard = self.seed.lock().map_err(|_| CoreError::Internal)?;
        let seed = match &mut *guard {
            Some(seed) => seed,
            empty => empty.insert(mnemonic::seed_from_entropy(&self.entropy, "")?),
        };
        f(seed)
    }

    pub fn entropy(&self) -> &[u8] {
        &self.entropy
    }

    pub fn from_word_indices(packed: Vec<u8>) -> Result<Arc<Self>> {
        let packed = Zeroizing::new(packed);
        let (pairs, odd) = packed.as_chunks::<2>();
        if !odd.is_empty() {
            return Err(crate::error::encoding("packed word indices have an odd length"));
        }
        let mut indices = Zeroizing::new(Vec::with_capacity(pairs.len()));
        indices.extend(pairs.iter().map(|&pair| u16::from_be_bytes(pair)));
        Self::new(mnemonic::indices_to_entropy(&indices)?)
    }

    fn sign_with<C: ChainSigner>(&self, network: Network, account: u32, plan: &C::Plan) -> Result<Signed> {
        C::check_plan(network, plan)?;
        self.with_seed(|seed| C::sign(seed, network, account, plan))
    }
}

#[uniffi::export]
impl Wallet {
    #[uniffi::constructor]
    pub fn generate(word_count: u8) -> Result<Arc<Self>> {
        Self::new(mnemonic::generate_entropy(word_count as u32)?)
    }

    #[uniffi::constructor]
    pub fn from_entropy(entropy: Vec<u8>) -> Result<Arc<Self>> {
        Self::new(Zeroizing::new(entropy))
    }

    #[uniffi::constructor]
    pub fn from_phrase(phrase: String) -> Result<Arc<Self>> {
        let phrase = Zeroizing::new(phrase);
        Self::new(mnemonic::phrase_to_entropy(&phrase)?)
    }

    pub fn word_count(&self) -> u8 {
        if self.entropy.len() == 16 { 12 } else { 24 }
    }

    #[expect(clippy::arithmetic_side_effects, reason = "at most 24 indices")]
    pub fn word_indices(&self) -> Result<Vec<u8>> {
        let indices = mnemonic::entropy_to_indices(&self.entropy)?;
        let mut packed = Zeroizing::new(Vec::with_capacity(indices.len() * 2));
        indices.iter().for_each(|i| packed.extend_from_slice(&i.to_be_bytes()));
        Ok(packed.to_vec())
    }

    pub fn entropy_for_storage(&self) -> Vec<u8> {
        self.entropy.to_vec()
    }

    pub fn share(self: Arc<Self>) -> Arc<Self> {
        self
    }

    pub fn derive_accounts(&self, network: Network, indexes: Vec<u32>) -> Result<Vec<DerivedAccount>> {
        self.with_seed(|seed| indexes.into_iter().map(|i| Ethereum::derive(seed, network, i)).collect())
    }

    pub fn sign(&self, network: Network, account: u32, plan: SignPlan) -> Result<Signed> {
        match plan.into_chain()? {
            ChainPlan::Evm(chain, req) => {
                let p = evm_params(chain, network, &req)?;
                Ethereum::build_with(p, &req)?;
                self.with_seed(|seed| Ethereum::sign_with(p, seed, account, &req))
            }
            ChainPlan::Btc(p) => self.sign_with::<Bitcoin>(network, account, &p),
            ChainPlan::Solana(p) => self.sign_with::<Solana>(network, account, &p),
            ChainPlan::Tron(p) => self.sign_with::<Tron>(network, account, &p),
        }
    }

    pub fn chain_keys(&self, network: Network, indexes: Vec<u32>, chains: Vec<ChainId>) -> Result<Vec<ChainKeyRow>> {
        let hint = indexes.len().saturating_mul(chains.len()).min(MAX_ROWS_HINT);
        self.with_seed(|seed| {
            let mut rows = Vec::with_capacity(hint);
            for &index in &indexes {
                for &chain in &chains {
                    let (account_pub, address) = match chain {
                        ChainId::Eth | ChainId::Bnb => key_row::<Ethereum>(seed, network, index)?,
                        ChainId::Btc => key_row::<Bitcoin>(seed, network, index)?,
                        ChainId::Tron => key_row::<Tron>(seed, network, index)?,
                        ChainId::Solana => key_row::<crate::solana::Solana>(seed, network, index)?,
                    };
                    rows.push(ChainKeyRow { index, chain, account_pub, address });
                }
            }
            Ok(rows)
        })
    }
}

const MAX_ROWS_HINT: usize = 1024;

fn key_row<C: ChainKeys>(seed: &Seed, network: Network, index: u32) -> Result<(Option<String>, String)> {
    let account = C::account_pub(seed, network, index)?;
    Ok((C::stored_pub(&account), C::receive_address(network, &account)?))
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChainKeyRow {
    pub index: u32,
    pub chain: ChainId,
    pub account_pub: Option<String>,
    pub address: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct QrMatrix {
    pub size: u32,
    pub modules: Vec<u8>,
}

#[uniffi::export]
pub fn qr_matrix(text: String) -> Result<QrMatrix> {
    let code = qrcode::QrCode::with_error_correction_level(text.as_bytes(), qrcode::EcLevel::H)
        .map_err(|_| crate::error::encoding("text too long for a QR code"))?;
    let size = code.width() as u32;
    let modules = code.to_colors().into_iter().map(|c| (c == qrcode::Color::Dark) as u8).collect();
    Ok(QrMatrix { size, modules })
}

#[uniffi::export]
pub fn wordlist() -> Vec<String> {
    mnemonic::wordlist().iter().map(|w| (*w).to_owned()).collect()
}

#[uniffi::export]
pub fn validate_address(chain: ChainId, network: Network, input: String) -> AddressCheck {
    match chain {
        ChainId::Eth | ChainId::Bnb => Ethereum::validate_address(network, &input),
        ChainId::Btc => Bitcoin::validate_address(network, &input),
        ChainId::Tron => Tron::validate_address(network, &input),
        ChainId::Solana => crate::solana::Solana::validate_address(network, &input),
    }
}

#[uniffi::export]
pub fn erc20_transfer_calldata(to: String, amount: String) -> Result<Vec<u8>> {
    Ok(abi::erc20_transfer(&address::parse(&to)?, &u256::parse_decimal(&amount)?))
}

pub fn erc20_balance_of_calldata(owner: String) -> Result<Vec<u8>> {
    Ok(abi::erc20_balance_of(&address::parse(&owner)?))
}

pub fn decode_uint256(data: Vec<u8>) -> Result<String> {
    abi::decode_uint256(&data)
}

pub fn decode_transfer_log(topics: Vec<Vec<u8>>, data: Vec<u8>) -> Result<abi::TransferLog> {
    abi::decode_transfer_log(&topics, &data)
}

#[uniffi::export]
pub fn keccak256(data: Vec<u8>) -> Vec<u8> {
    crate::keccak::keccak256(&data).to_vec()
}

fn evm_params(chain: EvmChain, network: Network, req: &EthRequest) -> Result<&'static evm::EvmParams> {
    evm::params(chain, network).ok_or(crate::CoreError::WrongChainId { chain_id: req.chain_id })
}

#[uniffi::export]
pub fn bnb_tokens(network: Network) -> Vec<String> {
    evm::params(EvmChain::Bnb, network).into_iter().flat_map(|p| p.tokens).map(address::to_checksum).collect()
}

pub fn chain_id_for(network: Network) -> u64 {
    eth::chain_id(network)
}

#[uniffi::export]
pub fn verify_signed(network: Network, plan: SignPlan, id: String, raw: Vec<u8>) -> Result<()> {
    match plan.into_chain()? {
        ChainPlan::Evm(chain, req) => Ethereum::verify_with(evm_params(chain, network, &req)?, &req, &id, &raw),
        ChainPlan::Btc(p) => Bitcoin::verify(network, &p, &id, &raw),
        ChainPlan::Solana(p) => Solana::verify(network, &p, &id, &raw),
        ChainPlan::Tron(p) => Tron::verify(network, &p, &id, &raw),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FeeLimits {
    pub max_gas_limit: u64,
    pub max_priority_fee_wei: String,
    pub max_fee_per_gas_wei: String,
}

#[uniffi::export]
pub fn fee_limits() -> FeeLimits {
    FeeLimits {
        max_gas_limit: eth::MAX_GAS_LIMIT,
        max_priority_fee_wei: eth::MAX_PRIORITY_FEE_WEI.to_string(),
        max_fee_per_gas_wei: eth::MAX_FEE_PER_GAS_WEI.to_string(),
    }
}

#[uniffi::export]
pub fn known_tokens(chain: ChainId, network: Network) -> Vec<String> {
    match chain {
        ChainId::Bnb => bnb_tokens(network),
        ChainId::Eth => eth::known_tokens(network).iter().map(address::to_checksum).collect(),
        ChainId::Btc => Vec::new(),
        ChainId::Tron => tron::known_tokens(network).iter().map(tron::address::encode).collect(),
        ChainId::Solana => crate::solana::known_tokens(network).iter().map(|s| s.to_string()).collect(),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct BtcUtxo {
    pub txid: String,
    pub vout: u32,
    pub value_sat: u64,
    pub change: u32,
    pub index: u32,
}

impl BtcUtxo {
    fn of(u: &btc::tx::Utxo) -> Self {
        BtcUtxo { txid: btc::tx::txid_hex(&u.txid), vout: u.vout, value_sat: u.value, change: u.change, index: u.index }
    }

    fn to_core(&self) -> Result<btc::tx::Utxo> {
        Ok(btc::tx::Utxo {
            txid: btc::tx::parse_txid(&self.txid)?,
            vout: self.vout,
            value: self.value_sat,
            change: self.change,
            index: self.index,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct BtcPlan {
    pub amount_sat: u64,
    pub fee_sat: u64,
    pub change_sat: u64,
    pub vbytes: u64,
    pub inputs: Vec<BtcUtxo>,
}

impl BtcPlan {
    fn of(p: &btc::tx::Plan) -> Self {
        BtcPlan {
            amount_sat: p.amount,
            fee_sat: p.fee,
            change_sat: p.change,
            vbytes: p.vbytes,
            inputs: p.inputs.iter().map(BtcUtxo::of).collect(),
        }
    }
}

#[uniffi::export]
pub fn btc_plan(
    network: Network,
    utxos: Vec<BtcUtxo>,
    to: String,
    amount_sat: Option<u64>,
    fee_rate_sat_vb: u64,
) -> Result<BtcPlan> {
    let utxos = utxos.iter().map(BtcUtxo::to_core).collect::<Result<Vec<_>>>()?;
    let to = btc::address::Address::parse(network, &to)?;
    Ok(BtcPlan::of(&btc::tx::plan(&utxos, &to, amount_sat, fee_rate_sat_vb)?))
}

#[uniffi::export]
pub fn btc_address(network: Network, account_xpub: String, change: u32, index: u32) -> Result<String> {
    btc::address_at(network, &account_xpub, change, index)
}

pub fn btc_script_pubkey(network: Network, address: String) -> Result<Vec<u8>> {
    Ok(btc::address::Address::parse(network, &address)?.script_pubkey())
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TronLimits {
    pub max_fee_limit_sun: u64,
    pub max_validity_ms: u64,
}

#[uniffi::export]
pub fn tron_limits() -> TronLimits {
    TronLimits { max_fee_limit_sun: tron::MAX_FEE_LIMIT_SUN, max_validity_ms: tron::MAX_VALIDITY_MS }
}

#[uniffi::export]
pub fn solana_ata(owner: String, mint: String) -> Result<String> {
    Ok(crate::codec::base58_encode(&solana::ata(&solana::key(&owner)?, &solana::key(&mint)?)?))
}
#[uniffi::export]
pub fn solana_message(network: Network, plan: SolanaPlan) -> Result<Vec<u8>> {
    solana::message(network, &plan)
}
#[uniffi::export]
pub fn solana_id(raw: Vec<u8>) -> Result<String> {
    let signature = match raw.split_first() {
        Some((1, rest)) if rest.len() > 64 => rest.first_chunk::<64>(),
        _ => None,
    };
    let signature = signature.ok_or_else(|| crate::error::encoding("invalid Solana transaction"))?;
    Ok(crate::codec::base58_encode(signature))
}
