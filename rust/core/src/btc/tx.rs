use k256::ecdsa::signature::hazmat::PrehashVerifier;
use k256::ecdsa::{Signature, SigningKey, VerifyingKey};

use super::address::Address;
use super::encoding::hash160;
use super::xpub::AccountPub;
use crate::codec::{hex_lower, sha256d};
use crate::error::{CoreError, Result, encoding};

pub const SEQUENCE_RBF: u32 = 0xffff_fffd;
pub const VERSION: u32 = 2;
pub const MAX_FEE_RATE_SAT_VB: u64 = 2_000;
pub const MAX_FEE_SAT: u64 = 5_000_000;
pub const MAX_MONEY: u64 = 2_100_000_000_000_000;
pub const MAX_STANDARD_VB: u64 = 100_000;
pub const CHANGE_DUST: u64 = 294;
const INPUT_VB: u64 = 68;
const OVERHEAD_VB: u64 = 11;
const P2WPKH_OUT_VB: u64 = 31;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Utxo {
    pub txid: [u8; 32],
    pub vout: u32,
    pub value: u64,
    pub change: u32,
    pub index: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Plan {
    pub inputs: Vec<Utxo>,
    pub amount: u64,
    pub fee: u64,
    pub change: u64,
    pub vbytes: u64,
}

#[expect(
    clippy::arithmetic_side_effects,
    reason = "inputs is a slice length: 68 * len stays below 2^64 for any slice of Utxo (56 bytes each), and real lists are tens of coins"
)]
fn vbytes(inputs: usize, recipient: &Address, with_change: bool) -> u64 {
    OVERHEAD_VB + INPUT_VB * inputs as u64 + recipient.output_vbytes() + if with_change { P2WPKH_OUT_VB } else { 0 }
}

fn coin_total(utxos: &[Utxo]) -> Result<u64> {
    let too_much = || encoding("amount above 21 million BTC");
    utxos.iter().try_fold(0u64, |sum, u| {
        if u.value > MAX_MONEY {
            return Err(too_much());
        }
        sum.checked_add(u.value).filter(|&t| t <= MAX_MONEY).ok_or_else(too_much)
    })
}

#[expect(
    clippy::arithmetic_side_effects,
    reason = "callers pass vb <= MAX_STANDARD_VB (100,000), so at most about 2 * 10^8"
)]
fn max_fee(vb: u64, change: bool) -> u64 {
    if change { vb * MAX_FEE_RATE_SAT_VB } else { (vb + P2WPKH_OUT_VB) * MAX_FEE_RATE_SAT_VB + CHANGE_DUST }
}

pub fn check(inputs: &[Utxo], to: &Address, amount: u64, fee: u64, change: u64) -> Result<Plan> {
    if inputs.is_empty() {
        return Err(encoding("a send needs at least one coin"));
    }
    let mut seen = std::collections::HashSet::new();
    if inputs.iter().any(|u| !seen.insert((u.txid, u.vout))) {
        return Err(encoding("the same coin is listed twice"));
    }
    let total = coin_total(inputs)?;
    let outgoing = amount.checked_add(fee).and_then(|v| v.checked_add(change));
    if outgoing != Some(total) {
        return Err(CoreError::SignedTxMismatch { field: "amounts".to_owned() });
    }
    if amount < to.dust_limit() {
        return Err(CoreError::AmountTooSmall);
    }
    if change != 0 && change < CHANGE_DUST {
        return Err(encoding("change below the dust limit"));
    }
    let vb = vbytes(inputs.len(), to, change > 0);
    if vb > MAX_STANDARD_VB {
        return Err(encoding("transaction above the standard size"));
    }
    if fee < vb {
        return Err(encoding("fee below 1 sat/vB"));
    }
    if fee > MAX_FEE_SAT || fee > max_fee(vb, change > 0) {
        return Err(CoreError::FeeTooHigh);
    }
    Ok(Plan { inputs: inputs.to_vec(), amount, fee, change, vbytes: vb })
}

#[expect(
    clippy::arithmetic_side_effects,
    reason = "fee_rate <= 2,000 and vbytes <= 100,000 (checked), coin values and amount <= 21 million BTC (checked, coin_total), so no sum reaches 2^64; each subtraction follows a >= check"
)]
pub fn plan(utxos: &[Utxo], to: &Address, amount: Option<u64>, fee_rate: u64) -> Result<Plan> {
    if fee_rate == 0 || fee_rate > MAX_FEE_RATE_SAT_VB {
        return Err(CoreError::FeeTooHigh);
    }
    let mut seen = std::collections::HashSet::new();
    if utxos.iter().any(|u| !seen.insert((u.txid, u.vout))) {
        return Err(encoding("the same coin is listed twice"));
    }
    if amount.is_some_and(|a| a > MAX_MONEY) {
        return Err(encoding("amount above 21 million BTC"));
    }
    coin_total(utxos)?;
    let mut coins = utxos.to_vec();
    coins.sort_by(|a, b| b.value.cmp(&a.value).then(a.txid.cmp(&b.txid)).then(a.vout.cmp(&b.vout)));
    if amount.is_none() {
        coins.retain(|u| u.value > INPUT_VB * fee_rate);
        while vbytes(coins.len(), to, false) > MAX_STANDARD_VB {
            coins.pop();
        }
    }
    let total = |c: &[Utxo]| c.iter().map(|u| u.value).sum::<u64>();
    let result = match amount {
        None => {
            let vb = vbytes(coins.len(), to, false);
            let fee = vb * fee_rate;
            let all = total(&coins);
            if coins.is_empty() || all <= fee || all - fee < to.dust_limit() {
                return Err(CoreError::InsufficientFunds);
            }
            Plan { amount: all - fee, fee, change: 0, vbytes: vb, inputs: coins }
        }
        Some(amount) => {
            if amount < to.dust_limit() {
                return Err(CoreError::AmountTooSmall);
            }
            let mut picked = Vec::new();
            let mut found = None;
            for c in coins {
                picked.push(c);
                if vbytes(picked.len(), to, true) > MAX_STANDARD_VB {
                    break;
                }
                let have = total(&picked);
                let fee_with = vbytes(picked.len(), to, true) * fee_rate;
                if have >= amount + fee_with && have - amount - fee_with >= CHANGE_DUST {
                    found = Some(Plan {
                        amount,
                        fee: fee_with,
                        change: have - amount - fee_with,
                        vbytes: vbytes(picked.len(), to, true),
                        inputs: picked.clone(),
                    });
                    break;
                }
                let fee_without = vbytes(picked.len(), to, false) * fee_rate;
                if have >= amount + fee_without {
                    found = Some(Plan {
                        amount,
                        fee: have - amount,
                        change: 0,
                        vbytes: vbytes(picked.len(), to, false),
                        inputs: picked.clone(),
                    });
                    break;
                }
            }
            found.ok_or(CoreError::InsufficientFunds)?
        }
    };
    if result.fee > MAX_FEE_SAT {
        return Err(CoreError::FeeTooHigh);
    }
    Ok(result)
}

fn varint(out: &mut Vec<u8>, n: u64) {
    match n {
        0..=0xfc => out.push(n as u8),
        0xfd..=0xffff => {
            out.push(0xfd);
            out.extend((n as u16).to_le_bytes());
        }
        _ => {
            out.push(0xfe);
            out.extend((n as u32).to_le_bytes());
        }
    }
}

fn outpoint(u: &Utxo) -> Vec<u8> {
    let mut o = u.txid;
    o.reverse();
    let mut v = o.to_vec();
    v.extend(u.vout.to_le_bytes());
    v
}

struct Output {
    value: u64,
    script: Vec<u8>,
}

fn serialize_outputs(outputs: &[Output]) -> Vec<u8> {
    let mut v = Vec::new();
    for o in outputs {
        v.extend(o.value.to_le_bytes());
        varint(&mut v, o.script.len() as u64);
        v.extend(&o.script);
    }
    v
}

#[allow(clippy::too_many_arguments)]
fn bip143(
    version: u32,
    prevouts: &[u8],
    sequences: &[u8],
    outpoint: &[u8],
    pubkey_hash: &[u8; 20],
    value: u64,
    sequence: u32,
    outputs: &[u8],
    locktime: u32,
) -> [u8; 32] {
    let mut pre = Vec::with_capacity(200);
    pre.extend(version.to_le_bytes());
    pre.extend(sha256d(prevouts));
    pre.extend(sha256d(sequences));
    pre.extend(outpoint);
    pre.extend([0x19, 0x76, 0xa9, 0x14]);
    pre.extend(pubkey_hash);
    pre.extend([0x88, 0xac]);
    pre.extend(value.to_le_bytes());
    pre.extend(sequence.to_le_bytes());
    pre.extend(sha256d(outputs));
    pre.extend(locktime.to_le_bytes());
    pre.extend(1u32.to_le_bytes());
    sha256d(&pre)
}

fn sighash(inputs: &[Utxo], outputs: &[Output], input: &Utxo, pubkey_hash: &[u8; 20]) -> [u8; 32] {
    let prevouts: Vec<u8> = inputs.iter().flat_map(outpoint).collect();
    let sequences: Vec<u8> = inputs.iter().flat_map(|_| SEQUENCE_RBF.to_le_bytes()).collect();
    bip143(
        VERSION,
        &prevouts,
        &sequences,
        &outpoint(input),
        pubkey_hash,
        input.value,
        SEQUENCE_RBF,
        &serialize_outputs(outputs),
        0,
    )
}

#[expect(
    clippy::arithmetic_side_effects,
    reason = "a DER integer of a 32-byte scalar is at most 33 bytes, so both lengths fit a u8"
)]
fn der(sig: &Signature) -> Vec<u8> {
    fn int(b: &[u8]) -> Vec<u8> {
        let s = crate::codec::trim_leading_zeros(b);
        let pad = s.first().is_none_or(|&x| x & 0x80 != 0);
        let mut v = vec![0x02, (s.len() + usize::from(pad)) as u8];
        if pad {
            v.push(0);
        }
        v.extend_from_slice(s);
        v
    }
    let (r, s) = sig.split_bytes();
    let (r, s) = (int(&r), int(&s));
    let mut v = vec![0x30, (r.len() + s.len()) as u8];
    v.extend(r);
    v.extend(s);
    v
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SignedBtc {
    pub txid: String,
    pub raw: Vec<u8>,
}

pub fn build_and_sign(
    account: &AccountPub,
    plan: &Plan,
    to: &Address,
    change_index: u32,
    key_for: impl Fn(u32, u32) -> Result<SigningKey>,
) -> Result<SignedBtc> {
    let mut outputs = vec![Output { value: plan.amount, script: to.script_pubkey() }];
    if plan.change > 0 {
        let change_pub = account.pubkey(1, change_index)?;
        outputs.push(Output { value: plan.change, script: [&[0x00, 0x14][..], &hash160(&change_pub)].concat() });
    }
    let outgoing = plan.amount.checked_add(plan.fee).and_then(|v| v.checked_add(plan.change));
    if outgoing != Some(coin_total(&plan.inputs)?) {
        return Err(CoreError::SignedTxMismatch { field: "amounts".to_owned() });
    }
    let mut witnesses = Vec::with_capacity(plan.inputs.len());
    for u in &plan.inputs {
        let pubkey = account.pubkey(u.change, u.index)?;
        let key = key_for(u.change, u.index)?;
        let derived = key.verifying_key().to_sec1_point(true);
        if derived.as_bytes() != pubkey {
            return Err(CoreError::SignedTxMismatch { field: "input key".to_owned() });
        }
        let h = sighash(&plan.inputs, &outputs, u, &hash160(&pubkey));
        let sig: Signature = key.sign_prehash_recoverable(&h).0;
        let sig = sig.normalize_s();
        VerifyingKey::from_sec1_bytes(&pubkey)
            .map_err(|_| CoreError::Internal)?
            .verify_prehash(&h, &sig)
            .map_err(|_| CoreError::SignedTxMismatch { field: "signature".to_owned() })?;
        let mut s = der(&sig);
        s.push(0x01);
        witnesses.push((s, pubkey));
    }
    let mut body = Vec::new();
    varint(&mut body, plan.inputs.len() as u64);
    for u in &plan.inputs {
        body.extend(outpoint(u));
        body.push(0);
        body.extend(SEQUENCE_RBF.to_le_bytes());
    }
    varint(&mut body, outputs.len() as u64);
    body.extend(serialize_outputs(&outputs));
    let mut txid = sha256d(&[&VERSION.to_le_bytes()[..], &body, &0u32.to_le_bytes()].concat());
    txid.reverse();
    let mut raw = Vec::new();
    raw.extend(VERSION.to_le_bytes());
    raw.extend([0x00, 0x01]);
    raw.extend(&body);
    for (sig, pubkey) in &witnesses {
        raw.push(2);
        varint(&mut raw, sig.len() as u64);
        raw.extend(sig);
        raw.push(33);
        raw.extend(pubkey);
    }
    raw.extend(0u32.to_le_bytes());
    let txid = hex_lower(&txid);
    verify_signed(&raw, &txid, plan, to, change_index, account)?;
    Ok(SignedBtc { txid, raw })
}

pub fn txid_hex(txid: &[u8; 32]) -> String {
    hex_lower(txid)
}

pub fn verify_signed(
    raw: &[u8],
    txid: &str,
    plan: &Plan,
    to: &Address,
    change_index: u32,
    account: &AccountPub,
) -> Result<()> {
    let bad = |f: &str| CoreError::SignedTxMismatch { field: f.to_owned() };
    let mut r = Reader { b: raw, i: 0 };
    if r.u32()? != VERSION || r.take(2)? != [0x00, 0x01] {
        return Err(bad("version"));
    }
    let n_in = r.varint()?;
    if n_in != plan.inputs.len() as u64 {
        return Err(bad("inputs"));
    }
    for u in &plan.inputs {
        if r.take(36)? != outpoint(u).as_slice() || r.varint()? != 0 || r.u32()? != SEQUENCE_RBF {
            return Err(bad("input"));
        }
    }
    let mut want = vec![Output { value: plan.amount, script: to.script_pubkey() }];
    if plan.change > 0 {
        want.push(Output {
            value: plan.change,
            script: [&[0x00, 0x14][..], &hash160(&account.pubkey(1, change_index)?)].concat(),
        });
    }
    if r.varint()? != want.len() as u64 {
        return Err(bad("outputs"));
    }
    for o in &want {
        let v = u64::from_le_bytes(r.array()?);
        let len = usize::try_from(r.varint()?).map_err(|_| bad("output"))?;
        if v != o.value || r.take(len)? != o.script.as_slice() {
            return Err(bad("output"));
        }
    }
    let witness_at = r.i;
    for u in &plan.inputs {
        if r.varint()? != 2 {
            return Err(bad("witness"));
        }
        let sig_len = usize::try_from(r.varint()?).map_err(|_| bad("signature"))?;
        let sig = r.take(sig_len)?;
        let key_len = usize::try_from(r.varint()?).map_err(|_| bad("input key"))?;
        let key = r.take(key_len)?;
        let pubkey = account.pubkey(u.change, u.index)?;
        if key != pubkey.as_slice() {
            return Err(bad("input key"));
        }
        let (der_sig, hash_type) = sig.split_last().map(|(t, d)| (d, *t)).ok_or_else(|| bad("signature"))?;
        let parsed = Signature::from_der(der_sig).map_err(|_| bad("signature"))?;
        if hash_type != 0x01 || parsed.normalize_s() != parsed || der(&parsed) != der_sig {
            return Err(bad("signature"));
        }
        let h = sighash(&plan.inputs, &want, u, &hash160(&pubkey));
        VerifyingKey::from_sec1_bytes(&pubkey)
            .map_err(|_| CoreError::Internal)?
            .verify_prehash(&h, &parsed)
            .map_err(|_| bad("signature"))?;
    }
    let witness_end = r.i;
    if r.u32()? != 0 || r.i != raw.len() {
        return Err(bad("locktime"));
    }
    let (Some(version), Some(body), Some(locktime)) = (raw.get(..4), raw.get(6..witness_at), raw.get(witness_end..))
    else {
        return Err(bad("txid"));
    };
    let mut id = sha256d(&[version, body, locktime].concat());
    id.reverse();
    if hex_lower(&id) != txid {
        return Err(bad("txid"));
    }
    Ok(())
}

struct Reader<'a> {
    b: &'a [u8],
    i: usize,
}

impl<'a> Reader<'a> {
    #[expect(clippy::arithmetic_side_effects, reason = "rest is a suffix of self.b")]
    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        let (s, rest) =
            self.b.get(self.i..).and_then(|r| r.split_at_checked(n)).ok_or_else(|| encoding("short transaction"))?;
        self.i = self.b.len() - rest.len();
        Ok(s)
    }
    fn array<const N: usize>(&mut self) -> Result<[u8; N]> {
        self.take(N)?.try_into().map_err(|_| encoding("short transaction"))
    }
    fn u32(&mut self) -> Result<u32> {
        Ok(u32::from_le_bytes(self.array()?))
    }
    fn varint(&mut self) -> Result<u64> {
        Ok(match self.array::<1>()? {
            [0xfd] => u16::from_le_bytes(self.array()?) as u64,
            [0xfe] => u32::from_le_bytes(self.array()?) as u64,
            [0xff] => u64::from_le_bytes(self.array()?),
            [n] => n as u64,
        })
    }
}

pub fn parse_txid(hex_str: &str) -> Result<[u8; 32]> {
    let s = hex_str.trim().trim_start_matches("0x");
    crate::codec::hex_decode(s).ok_or_else(|| encoding("txid must be 64 hex characters"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::chain::Network;
    use crate::hd;
    use crate::mnemonic::{self, Seed};

    const PHRASE: &str =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    fn seed() -> Seed {
        mnemonic::seed_from_entropy(&mnemonic::phrase_to_entropy(PHRASE).unwrap(), "").unwrap()
    }

    fn h(s: &str) -> Vec<u8> {
        hex::decode(s).unwrap()
    }

    #[test]
    fn bip143_native_p2wpkh_vector() {
        let prevouts = h(
            "fff7f7881a8099afa6940d42d1e7f6362bec38171ea3edf433541db4e4ad969f00000000ef51e1b804cc89d182d279655c3aa89e815b1b309fe287d9b2b55d57b90ec68a01000000",
        );
        let sequences = h("eeffffffffffffff");
        let outputs = h(
            "202cb206000000001976a9148280b37df378db99f66f85c95a783a76ac7a6d5988ac9093510d000000001976a9143bde42dbee7e4dbe6a21b2d50ce2f0167faa815988ac",
        );
        let pkh: [u8; 20] = h("1d0f172a0ecb48aee1be1f2687d2963ae33f71a1").try_into().unwrap();
        assert_eq!(hex::encode(sha256d(&prevouts)), "96b827c8483d4e9b96712b6713a7b68d6e8003a781feba36c31143470b4efd37");
        assert_eq!(
            hex::encode(sha256d(&sequences)),
            "52b0a642eea2fb7ae638c36f6252b6750293dbe574a806984b8e4d8548339a3b"
        );
        assert_eq!(hex::encode(sha256d(&outputs)), "863ef3e1a92afbfdb97f31ad0fc7683ee943e9abcf2501590ff8f6551f47e5e5");
        let got = bip143(1, &prevouts, &sequences, &prevouts[36..], &pkh, 600_000_000, 0xffff_ffff, &outputs, 0x11);
        assert_eq!(hex::encode(got), "c37af31116d1b27caf68aae9e3ac82f1477929014d5b917657d0eb49478cb670");
        let ours = serialize_outputs(&[
            Output { value: 112_340_000, script: h("76a9148280b37df378db99f66f85c95a783a76ac7a6d5988ac") },
            Output { value: 223_450_000, script: h("76a9143bde42dbee7e4dbe6a21b2d50ce2f0167faa815988ac") },
        ]);
        assert_eq!(ours, outputs);
        let txid: [u8; 32] = h("8ac60eb9575db5b2d987e29f301b5b819ea83a5c6579d282d189cc04b8e151ef").try_into().unwrap();
        let u = Utxo { txid, vout: 1, value: 600_000_000, change: 0, index: 0 };
        assert_eq!(outpoint(&u), prevouts[36..].to_vec());
    }

    #[test]
    fn bip143_native_p2wpkh_signature_reproduces() {
        let key =
            SigningKey::from_slice(&h("619c335025c7f4012e556c2a58b2506e30b8511b53ade95ea316fd8c3286feb9")).unwrap();
        let pubkey = key.verifying_key().to_sec1_point(true);
        assert_eq!(
            hex::encode(pubkey.as_bytes()),
            "025476c2e83188368da1ff3e292e7acafcdb3566bb0ad253f62fc70f07aeee6357"
        );
        assert_eq!(hex::encode(hash160(pubkey.as_bytes())), "1d0f172a0ecb48aee1be1f2687d2963ae33f71a1");
        let sighash: [u8; 32] =
            h("c37af31116d1b27caf68aae9e3ac82f1477929014d5b917657d0eb49478cb670").try_into().unwrap();
        let sig: Signature = key.sign_prehash_recoverable(&sighash).0.normalize_s();
        let mut der_sig = der(&sig);
        der_sig.push(0x01);
        assert_eq!(
            hex::encode(der_sig),
            "304402203609e17b84f6a7d30c80bfa610b5b4542f32a8a0d5447a12fb1366d7f01cc44a0220573a954c4518331561406f90300e8f3358f51928d43c212a8caed02de67eebee01"
        );
    }

    fn utxo(n: u8, value: u64, change: u32, index: u32) -> Utxo {
        Utxo { txid: [n; 32], vout: n as u32, value, change, index }
    }

    fn stranger() -> Address {
        Address::parse(Network::Mainnet, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4").unwrap()
    }

    #[test]
    fn plan_picks_largest_first_with_change() {
        let coins = [utxo(1, 10_000, 0, 0), utxo(2, 50_000, 1, 0), utxo(3, 20_000, 0, 0)];
        let p = plan(&coins, &stranger(), Some(30_000), 2).unwrap();
        assert_eq!(p.inputs.len(), 1);
        assert_eq!(p.inputs[0].value, 50_000);
        assert_eq!(p.vbytes, 11 + 68 + 31 + 31);
        assert_eq!(p.fee, p.vbytes * 2);
        assert_eq!(p.change, 50_000 - 30_000 - p.fee);
    }

    #[test]
    fn plan_leaves_dust_change_to_the_fee() {
        let coins = [utxo(1, 30_300, 0, 0)];
        let p = plan(&coins, &stranger(), Some(30_000), 1).unwrap();
        assert_eq!(p.change, 0);
        assert_eq!(p.fee, 300);
        assert_eq!(p.vbytes, 11 + 68 + 31);
    }

    #[test]
    fn plan_max_spends_everything_without_change() {
        let coins = [utxo(1, 10_000, 0, 0), utxo(2, 20_000, 1, 3)];
        let p = plan(&coins, &stranger(), None, 3).unwrap();
        assert_eq!(p.inputs.len(), 2);
        assert_eq!(p.change, 0);
        assert_eq!(p.amount + p.fee, 30_000);
        assert_eq!(p.fee, (11 + 68 * 2 + 31) * 3);
    }

    #[test]
    fn plan_refuses_duplicates_overflow_and_bad_txids() {
        assert!(plan(&[utxo(1, 10_000, 0, 0), utxo(1, 20_000, 0, 0)], &stranger(), None, 2).is_err());
        assert!(plan(&[utxo(1, u64::MAX - 100, 0, 0)], &stranger(), Some(1_000), 2).is_err());
        assert!(plan(&[utxo(1, 10_000, 0, 0)], &stranger(), Some(u64::MAX - 100), 2).is_err());
        assert!(parse_txid(&"é".repeat(32)).is_err());
        assert!(parse_txid(&"+a".repeat(32)).is_err());
        assert!(parse_txid(&"ab".repeat(32)).is_ok());
    }

    #[test]
    fn plan_refuses_a_coin_sum_that_would_wrap() {
        let coins: Vec<Utxo> = (0..8_785u32)
            .map(|i| {
                let mut txid = [0u8; 32];
                txid[..4].copy_from_slice(&i.to_be_bytes());
                Utxo { txid, vout: 0, value: MAX_MONEY, change: 0, index: 0 }
            })
            .collect();
        assert!(8_785u64.wrapping_mul(MAX_MONEY) <= MAX_MONEY, "the sum wraps below the cap");
        let refused = encoding("amount above 21 million BTC");
        assert_eq!(plan(&coins, &stranger(), None, 2).unwrap_err(), refused);
        assert_eq!(plan(&coins, &stranger(), Some(10_000), 2).unwrap_err(), refused);
        assert_eq!(check(&coins, &stranger(), 10_000, 1_000, 0).unwrap_err(), refused);
    }

    #[test]
    fn max_skips_coins_worth_less_than_their_fee() {
        let p = plan(&[utxo(1, 50_000, 0, 0), utxo(2, 100, 0, 1)], &stranger(), None, 2).unwrap();
        assert_eq!(p.inputs.len(), 1);
    }

    fn dusty(n: u32, value: u64) -> Vec<Utxo> {
        (0..n)
            .map(|i| {
                let mut txid = [0xd0u8; 32];
                txid[..4].copy_from_slice(&(i + 10).to_be_bytes());
                Utxo { txid, vout: 0, value, change: 0, index: i }
            })
            .collect()
    }

    #[test]
    fn fixed_amount_from_many_dust_coins() {
        let rate = 2;
        let dust = dusty(600, 100);
        let only_dust: u64 = dust.iter().map(|u| u.value).sum();

        let mut coins = dust.clone();
        coins.push(utxo(1, 80_000, 0, 0));
        let p = plan(&coins, &stranger(), Some(50_000), rate).unwrap();
        assert_eq!(p.inputs.len(), 1);
        assert_eq!(p.inputs[0].value, 80_000);
        assert_eq!(p.fee, (11 + 68 + 31 + 31) * rate);
        assert_eq!(p.change, 80_000 - 50_000 - p.fee);
        assert!(check(&p.inputs, &stranger(), p.amount, p.fee, p.change).is_ok());

        coins.push(utxo(2, 30_000, 1, 1));
        let p = plan(&coins, &stranger(), Some(100_000), rate).unwrap();
        assert_eq!(p.inputs.iter().map(|u| u.value).collect::<Vec<_>>(), vec![80_000, 30_000]);
        assert!(p.inputs.iter().all(|u| u.value > 68 * rate));
        assert_eq!(p.amount + p.fee + p.change, 110_000);
        assert!(check(&p.inputs, &stranger(), p.amount, p.fee, p.change).is_ok());

        let short = 110_000 - (11 + 68 * 2 + 31) * rate + 1;
        assert!(110_000 + only_dust > short);
        assert_eq!(plan(&coins, &stranger(), Some(short), rate), Err(CoreError::InsufficientFunds));

        let max = plan(&coins, &stranger(), None, rate).unwrap();
        assert_eq!(max.inputs.len(), 2);
        let p = plan(&coins, &stranger(), Some(max.amount), rate).unwrap();
        assert_eq!((p.inputs.len(), p.fee, p.change), (2, max.fee, 0));
        assert!(check(&p.inputs, &stranger(), p.amount, p.fee, p.change).is_ok());
    }

    #[test]
    fn fixed_amount_from_many_small_coins_stays_standard() {
        let rate = 2;
        let coins = dusty(2_000, 1_000);
        let p = plan(&coins, &stranger(), Some(300_000), rate).unwrap();
        let n = p.inputs.len() as u64;
        assert!(n > 300 && n < 400, "{n} inputs");
        assert!(p.vbytes <= MAX_STANDARD_VB);
        assert!(p.change == 0 || p.change >= CHANGE_DUST);
        assert_eq!(p.amount + p.fee + p.change, n * 1_000);
        assert!(check(&p.inputs, &stranger(), p.amount, p.fee, p.change).is_ok());
        assert!((n - 1) * 1_000 < 300_000 + vbytes(p.inputs.len() - 1, &stranger(), false) * rate);

        let most = MAX_STANDARD_VB / 68;
        assert_eq!(plan(&coins, &stranger(), Some(most * 1_000), rate), Err(CoreError::InsufficientFunds));
        let max = plan(&coins, &stranger(), None, rate).unwrap();
        assert!(max.vbytes <= MAX_STANDARD_VB);
        let p = plan(&coins, &stranger(), Some(max.amount), rate).unwrap();
        assert_eq!((p.inputs.len(), p.fee, p.change), (max.inputs.len(), max.fee, 0));
        assert!(check(&p.inputs, &stranger(), p.amount, p.fee, p.change).is_ok());
    }

    #[test]
    fn plan_refuses_short_funds_dust_and_wild_fees() {
        let coins = [utxo(1, 10_000, 0, 0)];
        assert_eq!(plan(&coins, &stranger(), Some(9_900), 2), Err(CoreError::InsufficientFunds));
        assert_eq!(plan(&coins, &stranger(), Some(100), 2), Err(CoreError::AmountTooSmall));
        assert_eq!(plan(&coins, &stranger(), Some(5_000), MAX_FEE_RATE_SAT_VB + 1), Err(CoreError::FeeTooHigh));
        assert_eq!(plan(&coins, &stranger(), Some(5_000), 0), Err(CoreError::FeeTooHigh));
        assert_eq!(plan(&[], &stranger(), None, 2), Err(CoreError::InsufficientFunds));
    }

    fn sign_with(coins: &[Utxo], amount: Option<u64>) -> SignedBtc {
        let s = seed();
        let acct = AccountPub::from_seed(&s, Network::Mainnet, 0).unwrap();
        let p = plan(coins, &stranger(), amount, 2).unwrap();
        build_and_sign(&acct, &p, &stranger(), 4, |c, i| {
            hd::derive(s.as_bytes(), &format!("m/84'/0'/0'/{c}/{i}"))?.signing_key()
        })
        .unwrap()
    }

    #[test]
    fn signed_send_has_rbf_change_on_the_internal_chain_and_valid_signatures() {
        let coins = [utxo(7, 100_000, 0, 0), utxo(8, 40_000, 1, 2)];
        let signed = sign_with(&coins, Some(120_000));
        let raw = &signed.raw;
        assert_eq!(&raw[..4], &2u32.to_le_bytes());
        assert_eq!(&raw[4..6], &[0x00, 0x01]);
        assert_eq!(raw[6], 2, "two inputs");
        for k in 0..2 {
            let at = 7 + k * 41;
            assert_eq!(raw[at + 36], 0);
            assert_eq!(&raw[at + 37..at + 41], &SEQUENCE_RBF.to_le_bytes());
        }
        let outs = 7 + 2 * 41;
        assert_eq!(raw[outs], 2, "recipient and change");
        let change_spk = &raw[outs + 1 + 8 + 1 + 22 + 8 + 1..outs + 1 + 8 + 1 + 22 + 8 + 1 + 22];
        let acct = AccountPub::from_seed(&seed(), Network::Mainnet, 0).unwrap();
        let want = [&[0x00, 0x14][..], &hash160(&acct.pubkey(1, 4).unwrap())].concat();
        assert_eq!(change_spk, &want[..], "change pays m/84'/0'/0'/1/4");
        assert_eq!(&raw[raw.len() - 4..], &[0, 0, 0, 0]);
        assert_eq!(signed.txid.len(), 64);
        assert_eq!(sign_with(&coins, Some(120_000)).raw, signed.raw);
    }

    #[test]
    fn signing_refuses_a_key_that_does_not_match_the_input() {
        let s = seed();
        let acct = AccountPub::from_seed(&s, Network::Mainnet, 0).unwrap();
        let p = plan(&[utxo(1, 50_000, 0, 0)], &stranger(), Some(10_000), 2).unwrap();
        let wrong = build_and_sign(&acct, &p, &stranger(), 0, |_, _| {
            hd::derive(s.as_bytes(), "m/84'/0'/1'/0/0")?.signing_key()
        });
        assert_eq!(wrong.unwrap_err(), CoreError::SignedTxMismatch { field: "input key".to_owned() });
    }
}
