#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("word {position} is not in the word list")]
    InvalidPhrase { position: u32 },
    #[error("phrase checksum does not match")]
    BadChecksum,
    #[error("phrase has {count} words, expected 12 or 24")]
    WrongWordCount { count: u32 },
    #[error("entropy has {len} bytes, expected 16 or 32")]
    InvalidEntropy { len: u32 },
    #[error("invalid address")]
    InvalidAddress,
    #[error("address checksum does not match")]
    BadAddressChecksum,
    #[error("the recipient is a token contract")]
    RecipientIsToken,
    #[error("the zero address")]
    ZeroAddress,
    #[error("fee too high")]
    FeeTooHigh,
    #[error("chain id {chain_id} does not match the network")]
    WrongChainId { chain_id: u64 },
    #[error("signed transaction does not match the request: {field}")]
    SignedTxMismatch { field: String },
    #[error("unknown token contract")]
    UnknownToken,
    #[error("encoding error: {msg}")]
    Encoding { msg: String },
    #[error("not enough funds for the amount and the fee")]
    InsufficientFunds,
    #[error("amount below the dust limit")]
    AmountTooSmall,
    #[error("random source failed")]
    Random,
    #[error("the key does not open this vault")]
    WrongKey,
    #[error("vault file not readable")]
    BadVault,
    #[error("internal error")]
    Internal,
}

pub type Result<T> = core::result::Result<T, CoreError>;

pub(crate) fn encoding(msg: &str) -> CoreError {
    CoreError::Encoding { msg: msg.to_owned() }
}
