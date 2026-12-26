use std::sync::Arc;

use argon2::{Algorithm, Argon2, AssociatedData, ParamsBuilder, Version};
use chacha20poly1305::aead::{Aead, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use zeroize::{Zeroize, Zeroizing};

use crate::error::{CoreError, Result};
use crate::ffi::Wallet;

type HmacSha256 = Hmac<Sha256>;

const KEY_LEN: usize = 32;
const ID_LEN: usize = 16;
const SALT_LEN: usize = 16;
const NONCE_LEN: usize = 24;
const TAG_LEN: usize = 16;

const PIN_TAG: u8 = b'P';
const SEED_TAG: u8 = b'S';
const FORMAT_VERSION: u8 = 1;

const PIN_HEADER_LEN: usize = 2 + 4 * 4 + SALT_LEN + ID_LEN;
const PIN_BLOB_LEN: usize = PIN_HEADER_LEN + NONCE_LEN + KEY_LEN + TAG_LEN;
const SEED_HEADER_LEN: usize = 2 + ID_LEN;

pub const MIN_M_KIB: u32 = 19 * 1024;
pub const MAX_M_KIB: u32 = 64 * 1024;
pub const MAX_T: u32 = 4;
pub const MAX_CHAIN: u32 = 100_000;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct KdfParams {
    pub m_kib: u32,
    pub t: u32,
    pub p: u32,
    pub chain: u32,
}

impl KdfParams {
    fn check(&self) -> Result<()> {
        let ok = (MIN_M_KIB..=MAX_M_KIB).contains(&self.m_kib)
            && (1..=MAX_T).contains(&self.t)
            && self.p == 1
            && (1..=MAX_CHAIN).contains(&self.chain)
            && (self.m_kib >= 46 * 1024 || self.t >= 2);
        if ok { Ok(()) } else { Err(CoreError::BadVault) }
    }
}

fn random<const N: usize>() -> Result<[u8; N]> {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).map_err(|_| CoreError::Random)?;
    Ok(b)
}

fn hmac(key: &[u8], parts: &[&[u8]]) -> Zeroizing<[u8; 32]> {
    let mut mac = <HmacSha256 as KeyInit>::new_from_slice(key).expect("HMAC takes any key length");
    parts.iter().for_each(|p| mac.update(p));
    let mut out = Zeroizing::new([0u8; 32]);
    out.copy_from_slice(&mac.finalize().into_bytes());
    out
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

fn seal(key: &[u8; KEY_LEN], aad: &[u8], plain: &[u8]) -> Result<(Vec<u8>, [u8; NONCE_LEN])> {
    let nonce: [u8; NONCE_LEN] = random()?;
    let cipher = XChaCha20Poly1305::new_from_slice(key).map_err(|_| CoreError::Internal)?;
    let ct = cipher
        .encrypt(&XNonce::from(nonce), Payload { msg: plain, aad })
        .map_err(|_| CoreError::Internal)?;
    Ok((ct, nonce))
}

fn open(key: &[u8; KEY_LEN], aad: &[u8], nonce: &[u8], ct: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    let cipher = XChaCha20Poly1305::new_from_slice(key).map_err(|_| CoreError::Internal)?;
    let nonce: [u8; NONCE_LEN] = nonce.try_into().map_err(|_| CoreError::WrongKey)?;
    cipher
        .decrypt(&XNonce::from(nonce), Payload { msg: ct, aad })
        .map(Zeroizing::new)
        .map_err(|_| CoreError::WrongKey)
}

#[derive(uniffi::Object)]
pub struct MasterKey {
    key: Zeroizing<[u8; KEY_LEN]>,
    id: [u8; ID_LEN],
}

impl std::fmt::Debug for MasterKey {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("MasterKey")
    }
}

impl MasterKey {
    fn seed_aad(&self, vault_id: u64) -> Vec<u8> {
        let mut aad = Vec::with_capacity(13 + SEED_HEADER_LEN + 8);
        aad.extend_from_slice(b"flick-seed-v2");
        aad.push(SEED_TAG);
        aad.push(FORMAT_VERSION);
        aad.extend_from_slice(&self.id);
        aad.extend_from_slice(&vault_id.to_be_bytes());
        aad
    }
}

#[uniffi::export]
impl MasterKey {
    #[uniffi::constructor]
    pub fn generate() -> Result<Arc<Self>> {
        let mut key = Zeroizing::new([0u8; KEY_LEN]);
        getrandom::fill(key.as_mut()).map_err(|_| CoreError::Random)?;
        Ok(Arc::new(MasterKey { key, id: random()? }))
    }

    #[uniffi::constructor]
    pub fn from_wrap(bytes: Vec<u8>) -> Result<Arc<Self>> {
        let bytes = Zeroizing::new(bytes);
        if bytes.len() != ID_LEN + KEY_LEN {
            return Err(CoreError::BadVault);
        }
        let mut key = Zeroizing::new([0u8; KEY_LEN]);
        key.copy_from_slice(&bytes[ID_LEN..]);
        let mut id = [0u8; ID_LEN];
        id.copy_from_slice(&bytes[..ID_LEN]);
        Ok(Arc::new(MasterKey { key, id }))
    }

    pub fn bytes_for_wrap(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(ID_LEN + KEY_LEN);
        out.extend_from_slice(&self.id);
        out.extend_from_slice(self.key.as_ref());
        out
    }

    pub fn id(&self) -> Vec<u8> {
        self.id.to_vec()
    }

    pub fn seal_wallet(&self, vault_id: u64, wallet: Arc<Wallet>) -> Result<Vec<u8>> {
        let mut out = Vec::with_capacity(SEED_HEADER_LEN + NONCE_LEN + 32 + TAG_LEN);
        out.push(SEED_TAG);
        out.push(FORMAT_VERSION);
        out.extend_from_slice(&self.id);
        let (ct, nonce) = seal(&self.key, &self.seed_aad(vault_id), wallet.entropy())?;
        out.extend_from_slice(&nonce);
        out.extend_from_slice(&ct);
        Ok(out)
    }

    pub fn open_wallet(&self, vault_id: u64, blob: Vec<u8>) -> Result<Arc<Wallet>> {
        if blob.len() < SEED_HEADER_LEN + NONCE_LEN + TAG_LEN || blob[0] != SEED_TAG || blob[1] != FORMAT_VERSION {
            return Err(CoreError::WrongKey);
        }
        if !ct_eq(&blob[2..SEED_HEADER_LEN], &self.id) {
            return Err(CoreError::WrongKey);
        }
        let n = SEED_HEADER_LEN + NONCE_LEN;
        let entropy = open(&self.key, &self.seed_aad(vault_id), &blob[SEED_HEADER_LEN..n], &blob[n..])?;
        Wallet::from_entropy(entropy.to_vec()).map_err(|_| CoreError::WrongKey)
    }
}

#[uniffi::export]
pub fn seed_blob_key_id(blob: Vec<u8>) -> Result<Vec<u8>> {
    if blob.len() < SEED_HEADER_LEN || blob[0] != SEED_TAG || blob[1] != FORMAT_VERSION {
        return Err(CoreError::BadVault);
    }
    Ok(blob[2..SEED_HEADER_LEN].to_vec())
}

struct PinHeader {
    params: KdfParams,
    salt: [u8; SALT_LEN],
    key_id: [u8; ID_LEN],
}

impl PinHeader {
    fn encode(&self) -> Vec<u8> {
        let mut h = Vec::with_capacity(PIN_HEADER_LEN);
        h.push(PIN_TAG);
        h.push(FORMAT_VERSION);
        for v in [self.params.m_kib, self.params.t, self.params.p, self.params.chain] {
            h.extend_from_slice(&v.to_be_bytes());
        }
        h.extend_from_slice(&self.salt);
        h.extend_from_slice(&self.key_id);
        h
    }

    fn parse(blob: &[u8]) -> Result<Self> {
        if blob.len() != PIN_BLOB_LEN || blob[0] != PIN_TAG || blob[1] != FORMAT_VERSION {
            return Err(CoreError::BadVault);
        }
        let u = |i: usize| u32::from_be_bytes(blob[i..i + 4].try_into().unwrap());
        let params = KdfParams { m_kib: u(2), t: u(6), p: u(10), chain: u(14) };
        params.check()?;
        let mut salt = [0u8; SALT_LEN];
        salt.copy_from_slice(&blob[18..18 + SALT_LEN]);
        let mut key_id = [0u8; ID_LEN];
        key_id.copy_from_slice(&blob[34..34 + ID_LEN]);
        Ok(PinHeader { params, salt, key_id })
    }
}

#[uniffi::export]
pub fn pin_wrap_key_id(blob: Vec<u8>) -> Result<Vec<u8>> {
    Ok(PinHeader::parse(&blob)?.key_id.to_vec())
}

#[uniffi::export]
pub fn pin_wrap_params(blob: Vec<u8>) -> Result<KdfParams> {
    Ok(PinHeader::parse(&blob)?.params)
}

fn check_pin(pin: &[u8]) -> Result<()> {
    if pin.len() == 6 && pin.iter().all(u8::is_ascii_digit) {
        Ok(())
    } else {
        Err(crate::error::encoding("a PIN is 6 digits"))
    }
}

pub fn argon2id(pin: &[u8], salt: &[u8], params: &KdfParams) -> Result<Zeroizing<Vec<u8>>> {
    argon2id_full(pin, salt, &[], &[], params.m_kib, params.t, params.p)
}

pub fn argon2id_full(
    pwd: &[u8],
    salt: &[u8],
    secret: &[u8],
    ad: &[u8],
    m_kib: u32,
    t: u32,
    lanes: u32,
) -> Result<Zeroizing<Vec<u8>>> {
    let mut b = ParamsBuilder::new();
    b.m_cost(m_kib).t_cost(t).p_cost(lanes).output_len(32);
    if !ad.is_empty() {
        b.data(AssociatedData::new(ad).map_err(|_| CoreError::Internal)?);
    }
    let params = b.build().map_err(|_| CoreError::BadVault)?;
    let argon = if secret.is_empty() {
        Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
    } else {
        Argon2::new_with_secret(secret, Algorithm::Argon2id, Version::V0x13, params).map_err(|_| CoreError::Internal)?
    };
    let mut out = Zeroizing::new(vec![0u8; 32]);
    argon.hash_password_into(pwd, salt, &mut out).map_err(|_| CoreError::Internal)?;
    Ok(out)
}

#[derive(uniffi::Object)]
pub struct PinDerivation {
    a: Zeroizing<[u8; 32]>,
    header: Vec<u8>,
    fresh: bool,
}

impl PinDerivation {
    fn derive(pin: Vec<u8>, header: PinHeader, fresh: bool) -> Result<Arc<Self>> {
        let pin = Zeroizing::new(pin);
        check_pin(&pin)?;
        let out = argon2id(&pin, &header.salt, &header.params)?;
        let mut a = Zeroizing::new([0u8; 32]);
        a.copy_from_slice(&out);
        Ok(Arc::new(PinDerivation { a, header: header.encode(), fresh }))
    }

    fn kek(&self, chain_output: &[u8]) -> Result<Zeroizing<[u8; 32]>> {
        if chain_output.len() != 32 {
            return Err(CoreError::BadVault);
        }
        Ok(hmac(self.a.as_ref(), &[b"flick-pin-kek-v1", chain_output]))
    }
}

#[uniffi::export]
impl PinDerivation {
    #[uniffi::constructor]
    pub fn for_new(pin: Vec<u8>, params: KdfParams) -> Result<Arc<Self>> {
        let pin = Zeroizing::new(pin);
        params.check()?;
        Self::derive(pin.to_vec(), PinHeader { params, salt: random()?, key_id: [0u8; ID_LEN] }, true)
    }

    #[uniffi::constructor]
    pub fn for_wrap(pin: Vec<u8>, blob: Vec<u8>) -> Result<Arc<Self>> {
        let pin = Zeroizing::new(pin);
        let header = PinHeader::parse(&blob)?;
        Self::derive(pin.to_vec(), header, false)
    }

    pub fn chain_input(&self) -> Vec<u8> {
        hmac(self.a.as_ref(), &[b"flick-pin-chain-v1"]).to_vec()
    }

    pub fn wrap(&self, master: Arc<MasterKey>, chain_output: Vec<u8>) -> Result<Vec<u8>> {
        let mut chain_output = Zeroizing::new(chain_output);
        if !self.fresh {
            return Err(CoreError::Internal);
        }
        let kek = self.kek(&chain_output)?;
        chain_output.zeroize();
        let mut header = self.header.clone();
        header[34..34 + ID_LEN].copy_from_slice(&master.id);
        let (ct, nonce) = seal(&kek, &header, master.key.as_ref())?;
        let mut out = header;
        out.extend_from_slice(&nonce);
        out.extend_from_slice(&ct);
        Ok(out)
    }

    pub fn unwrap(&self, blob: Vec<u8>, chain_output: Vec<u8>) -> Result<Arc<MasterKey>> {
        let chain_output = Zeroizing::new(chain_output);
        let header = PinHeader::parse(&blob)?;
        if self.fresh || !ct_eq(&blob[..PIN_HEADER_LEN], &self.header) {
            return Err(CoreError::BadVault);
        }
        let kek = self.kek(&chain_output)?;
        let key = open(&kek, &blob[..PIN_HEADER_LEN], &blob[PIN_HEADER_LEN..PIN_HEADER_LEN + NONCE_LEN], &blob[PIN_HEADER_LEN + NONCE_LEN..])?;
        if key.len() != KEY_LEN {
            return Err(CoreError::WrongKey);
        }
        let mut k = Zeroizing::new([0u8; KEY_LEN]);
        k.copy_from_slice(&key);
        Ok(Arc::new(MasterKey { key: k, id: header.key_id }))
    }
}

#[uniffi::export]
pub fn wallet_same(a: Arc<Wallet>, b: Arc<Wallet>) -> bool {
    ct_eq(a.entropy(), b.entropy())
}

const KEYPAD_LINES: [&[u8; 3]; 9] = [b"123", b"456", b"789", b"147", b"258", b"369", b"580", b"159", b"357"];

fn is_line(s: &[u8]) -> bool {
    KEYPAD_LINES.iter().any(|l| s == &l[..] || s.iter().eq(l.iter().rev()))
}

fn days_in(month: u32) -> u32 {
    match month {
        2 => 29,
        4 | 6 | 9 | 11 => 30,
        1..=12 => 31,
        _ => 0,
    }
}

fn is_date(d: u32, m: u32) -> bool {
    d >= 1 && d <= days_in(m)
}

fn weak(d: &[u8; 6]) -> bool {
    let n = |i: usize, j: usize| (d[i] as u32) * 10 + d[j] as u32;
    let all_same = d.iter().all(|&x| x == d[0]);
    let run = |step: i8| d.windows(2).all(|w| w[1] as i8 - w[0] as i8 == step);
    let pairs = d[0..2] == d[2..4] && d[2..4] == d[4..6];
    let triples = d[0..3] == d[3..6];
    let mirrored = d[0] == d[5] && d[1] == d[4] && d[2] == d[3];
    let digits: Vec<u8> = d.iter().map(|x| b'0' + x).collect();
    let keypad = is_line(&digits[0..3]) && is_line(&digits[3..6]);
    let dates = is_date(n(0, 1), n(2, 3)) || is_date(n(2, 3), n(0, 1)) || is_date(n(4, 5), n(2, 3));
    all_same || run(1) || run(-1) || pairs || triples || mirrored || keypad || dates
}

#[uniffi::export]
pub fn pin_is_weak(pin: String) -> bool {
    let b = pin.as_bytes();
    if b.len() != 6 || !b.iter().all(u8::is_ascii_digit) {
        return true;
    }
    let mut d = [0u8; 6];
    b.iter().enumerate().for_each(|(i, c)| d[i] = c - b'0');
    weak(&d)
}

pub fn weak_pin_count() -> u32 {
    (0..1_000_000u32)
        .filter(|v| {
            let s = format!("{v:06}");
            pin_is_weak(s)
        })
        .count() as u32
}
