#![cfg_attr(
    not(test),
    deny(
        clippy::unwrap_used,
        clippy::expect_used,
        clippy::panic,
        clippy::unreachable,
        clippy::todo,
        clippy::unimplemented,
        clippy::indexing_slicing,
        clippy::string_slice,
        clippy::arithmetic_side_effects
    )
)]

uniffi::setup_scaffolding!();

pub mod address_book;
pub mod btc;
pub mod chain;
pub mod codec;
pub mod error;
pub mod eth;
pub mod ffi;
pub mod hd;
pub mod keccak;
pub mod mnemonic;
pub mod notice;
pub mod naming;
pub mod slip10;
pub mod tron;
pub mod vault;
pub mod watch;

pub use error::CoreError;
pub mod solana;

#[cfg(test)]
mod dynamic;
