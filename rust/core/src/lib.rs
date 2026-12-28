uniffi::setup_scaffolding!();

pub mod btc;
pub mod chain;
pub mod codec;
pub mod error;
pub mod eth;
pub mod ffi;
pub mod hd;
pub mod keccak;
pub mod mnemonic;
pub mod slip10;
pub mod tron;
pub mod vault;

pub use error::CoreError;
pub mod solana;

#[cfg(test)]
mod dynamic;
