use super::*;
use crate::chain::{ChainSigner, Signed};
use ed25519_dalek::{Signature, Signer, SigningKey};

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SolanaPlan {
    pub from: String,
    pub to: String,
    pub amount: u64,
    pub mint: Option<String>,
    pub create: bool,
    pub blockhash: String,
    pub units: u32,
    pub price: u64,
}
const COMPUTE: &str = "ComputeBudget111111111111111111111111111111";
struct Ix(Key, Vec<Key>, Vec<u8>);

pub fn message(n: Network, p: &SolanaPlan) -> Result<Vec<u8>> {
    if p.amount == 0 {
        return Err(CoreError::AmountTooSmall);
    }
    if !(1..=200_000).contains(&p.units) || p.price > 1_000_000 {
        return Err(CoreError::FeeTooHigh);
    }
    let payer = wallet(&p.from)?;
    let dest = wallet(&p.to)?;
    if dest == payer || known_tokens(n).contains(&p.to.as_str()) {
        return Err(CoreError::InvalidAddress);
    }
    let budget = key(COMPUTE)?;
    let mut instructions = vec![
        Ix(budget, vec![], [&[2][..], &p.units.to_le_bytes()].concat()),
        Ix(budget, vec![], [&[3][..], &p.price.to_le_bytes()].concat()),
    ];
    let mut readonly = vec![budget];
    let mut writable = vec![];
    if let Some(m) = &p.mint {
        let decimals = token_decimals(n, m).ok_or(CoreError::UnknownToken)?;
        let mint = key(m)?;
        let token = key(TOKEN)?;
        let src = ata(&payer, &mint)?;
        let dst = ata(&dest, &mint)?;
        writable.extend([src, dst]);
        readonly.extend([mint, token]);
        if p.create {
            let associated = key(ASSOCIATED)?;
            readonly.extend([dest, [0; 32], associated]);
            instructions.push(Ix(associated, vec![payer, dst, dest, mint, [0; 32], token], vec![1]));
        }
        instructions.push(Ix(
            token,
            vec![src, mint, dst, payer],
            [&[12][..], &p.amount.to_le_bytes(), &[decimals]].concat(),
        ));
    } else {
        if p.create {
            return Err(CoreError::UnknownToken);
        }
        writable.push(dest);
        readonly.push([0; 32]);
        instructions.push(Ix([0; 32], vec![payer, dest], [&2u32.to_le_bytes()[..], &p.amount.to_le_bytes()].concat()));
    }
    writable.sort_unstable();
    readonly.sort_unstable();
    let mut out = vec![1, 0, readonly.len() as u8];
    let keys: Vec<_> = std::iter::once(payer).chain(writable).chain(readonly).collect();
    out.push(keys.len() as u8);
    for (i, k) in keys.iter().enumerate() {
        if keys.iter().take(i).any(|x| x == k) {
            return Err(CoreError::InvalidAddress);
        }
        out.extend(k)
    }
    out.extend(key(&p.blockhash)?);
    out.push(instructions.len() as u8);
    let index = |k: Key| keys.iter().position(|x| *x == k).map(|i| i as u8).ok_or(CoreError::Internal);
    for Ix(program, accounts, data) in instructions {
        out.extend([index(program)?, accounts.len() as u8]);
        for account in accounts {
            out.push(index(account)?);
        }
        out.push(data.len() as u8);
        out.extend(data)
    }
    Ok(out)
}
fn mismatch(field: &str) -> CoreError {
    CoreError::SignedTxMismatch { field: field.into() }
}
impl ChainSigner for Solana {
    type Plan = SolanaPlan;
    fn check_plan(n: Network, p: &SolanaPlan) -> Result<()> {
        message(n, p).map(drop)
    }
    fn sign(seed: &Seed, n: Network, i: u32, p: &SolanaPlan) -> Result<Signed> {
        let msg = message(n, p)?;
        hd::check_index(i)?;
        let k = slip10::derive(seed.as_bytes(), &Self::account_path(n, i))?;
        if k.public_key() != key(&p.from)? {
            return Err(mismatch("from"));
        }
        let sig = SigningKey::from_bytes(k.private_key()).sign(&msg).to_bytes();
        let raw = [&[1][..], &sig, &msg].concat();
        let id = base58_encode(&sig);
        Self::verify(n, p, &id, &raw)?;
        Ok(Signed { id, raw })
    }
    fn verify(n: Network, p: &SolanaPlan, id: &str, raw: &[u8]) -> Result<()> {
        let msg = message(n, p)?;
        let (sig, signed) = match raw.split_first() {
            Some((1, rest)) => rest.split_first_chunk::<64>(),
            _ => None,
        }
        .ok_or_else(|| mismatch("message"))?;
        if signed != msg.as_slice() {
            return Err(mismatch("message"));
        }
        if base58_encode(sig) != id {
            return Err(mismatch("id"));
        }
        let sig = Signature::from_slice(sig).map_err(|_| mismatch("signature"))?;
        VerifyingKey::from_bytes(&key(&p.from)?)
            .map_err(|_| CoreError::InvalidAddress)?
            .verify_strict(&msg, &sig)
            .map_err(|_| mismatch("signature"))
    }
}
