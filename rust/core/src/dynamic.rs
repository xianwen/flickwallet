use std::panic::{AssertUnwindSafe, catch_unwind, resume_unwind};

use k256::ecdsa::SigningKey;
use zeroize::Zeroizing;

use crate::btc::address::Address as BtcAddress;
use crate::btc::encoding::{segwit_decode, segwit_encode};
use crate::btc::tx as btc_tx;
use crate::btc::xpub::AccountPub;
use crate::chain::{AddressCheck, ChainId, ChainKeys, ChainSigner, Network};
use crate::codec::{base58_decode, base58_encode, base58check_decode, base58check_encode, hex_lower};
use crate::error::CoreError;
use crate::eth::tx::Eip1559Tx;
use crate::eth::{abi, address as eth_address, rlp, u256, verify as eth_verify};
use crate::ffi::{self, Wallet};
use crate::mnemonic::{self, Seed};
use crate::tron::proto::{Field, Value, put_varint, read_fields};
use crate::tron::{self, Tron, TronPlan, address as tron_address, verify as tron_verify};
use crate::vault::{self, MasterKey};

const DEFAULT_SEED: u64 = 0x0d1a_2026_1227_0629;
const MAX_SCALE: u64 = 200;

struct Rng(u64);

impl Rng {
    fn for_case(seed: u64, name: &str, case: u64) -> Rng {
        let name_hash =
            name.bytes().fold(0xcbf2_9ce4_8422_2325u64, |h, b| (h ^ b as u64).wrapping_mul(0x100_0000_01b3));
        let mut r = Rng(seed ^ name_hash);
        r.0 = r.next() ^ case.wrapping_mul(0xD1B5_4A32_D192_ED03);
        r.next();
        r
    }

    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn below(&mut self, n: u64) -> u64 {
        self.next() % n
    }

    fn upto(&mut self, max: usize) -> usize {
        self.below(max as u64 + 1) as usize
    }

    fn chance(&mut self, one_in: u64) -> bool {
        self.below(one_in) == 0
    }

    fn bytes<const N: usize>(&mut self) -> [u8; N] {
        let mut out = [0u8; N];
        out.iter_mut().for_each(|b| *b = self.next() as u8);
        out
    }

    fn vec(&mut self, len: usize) -> Vec<u8> {
        (0..len).map(|_| self.next() as u8).collect()
    }

    fn vec_upto(&mut self, base: usize, extra: usize) -> Vec<u8> {
        let len = base + self.upto(extra);
        self.vec(len)
    }

    fn pick<T: Copy>(&mut self, items: &[T]) -> T {
        items[self.below(items.len() as u64) as usize]
    }

    fn scaled_u64(&mut self) -> u64 {
        match self.below(4) {
            0 => self.below(300),
            1 => {
                let p = 1u64 << self.below(64);
                p.wrapping_add(self.below(3)).wrapping_sub(1)
            }
            2 => u64::MAX - self.below(300),
            _ => self.next() >> self.below(64),
        }
    }

    fn scaled_u256(&mut self) -> [u8; 32] {
        let mut out = [0u8; 32];
        let len = self.upto(32);
        for b in &mut out[32 - len..] {
            *b = self.next() as u8;
        }
        if self.chance(8) {
            out[32 - len..].fill(0xff);
        }
        out
    }
}

fn env_u64(name: &str) -> Option<u64> {
    let v = std::env::var(name).ok()?;
    let v = v.trim();
    let parsed = match v.strip_prefix("0x") {
        Some(hex) => u64::from_str_radix(hex, 16).ok(),
        None => v.parse().ok(),
    };
    Some(parsed.unwrap_or_else(|| panic!("{name}={v:?} is not a 64-bit number")))
}

fn run(name: &str, cases: u64, mut body: impl FnMut(&mut Rng)) {
    let seed = env_u64("FLICK_SEED").unwrap_or(DEFAULT_SEED);
    let scale = env_u64("FLICK_SCALE").unwrap_or(1).clamp(1, MAX_SCALE);
    let total = cases * scale;
    let only = env_u64("FLICK_CASE");
    let range = match only {
        Some(c) => c..c + 1,
        None => 0..total,
    };
    for case in range {
        let mut rng = Rng::for_case(seed, name, case);
        if let Err(panic) = catch_unwind(AssertUnwindSafe(|| body(&mut rng))) {
            eprintln!(
                "dynamic: {name} failed at case {case} of {total} (seed {seed}). Replay from rust/core:\n  \
                 FLICK_SEED={seed} FLICK_CASE={case} cargo test --locked --lib dynamic::{name} -- --exact --nocapture"
            );
            resume_unwind(panic);
        }
    }
    let ran = only.map_or(total, |_| 1);
    println!("dynamic: {name}: {ran} cases, seed {seed}, scale {scale}");
}

const B58: &[u8] = b"123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
const BECH32: &[u8] = b"qpzry9x8gf2tvdw0s3jn54khce6mua7l";
const POOL: &str =
    "019abcqplxzABCOITX:?=&/.-+ \t\n\r\0\u{a0}\u{200b}\u{feff}\u{2028}éßİſ\u{212a}\u{ff10}\u{ff21}а€\u{1f600}";

fn pool_char(rng: &mut Rng) -> char {
    let n = POOL.chars().count();
    POOL.chars().nth(rng.below(n as u64) as usize).unwrap()
}

fn random_text(rng: &mut Rng, max_len: usize) -> String {
    let len = rng.upto(max_len);
    (0..len)
        .map(|_| match rng.below(3) {
            0 => pool_char(rng),
            1 => rng.pick(B58) as char,
            _ => rng.pick(BECH32) as char,
        })
        .collect()
}

fn mutate_text(rng: &mut Rng, s: &str) -> String {
    let mut c: Vec<char> = s.chars().collect();
    let at = |rng: &mut Rng, n: usize| rng.below(n.max(1) as u64) as usize;
    match rng.below(10) {
        0 if !c.is_empty() => {
            let i = at(rng, c.len());
            c[i] = pool_char(rng);
        }
        1 => {
            let i = rng.upto(c.len());
            c.insert(i, pool_char(rng));
        }
        2 if !c.is_empty() => {
            let i = at(rng, c.len());
            c.remove(i);
        }
        3 if c.len() > 1 => {
            let i = at(rng, c.len() - 1);
            c.swap(i, i + 1);
        }
        4 if !c.is_empty() => {
            let i = at(rng, c.len());
            c[i] = if c[i].is_ascii_uppercase() { c[i].to_ascii_lowercase() } else { c[i].to_ascii_uppercase() };
        }
        5 => {
            let ws = rng.pick(&[' ', '\t', '\n', '\u{a0}', '\u{200b}', '\u{feff}']);
            if rng.chance(2) {
                c.insert(0, ws);
            } else {
                c.push(ws);
            }
        }
        6 => c.truncate(rng.upto(c.len())),
        7 if !c.is_empty() => {
            let i = at(rng, c.len());
            let j = (i + 1 + rng.upto(4)).min(c.len());
            let piece: Vec<char> = c[i..j].to_vec();
            c.splice(j..j, piece);
        }
        8 => {
            let p = rng.pick(&["bitcoin:", "ethereum:", "tron:", "solana:", "0x", "T", "bc1", "tb1"]);
            return format!("{p}{}", c.into_iter().collect::<String>());
        }
        _ => {
            let i = at(rng, c.len());
            c.insert(i.min(c.len()), rng.pick(B58) as char);
        }
    }
    c.into_iter().collect()
}

fn substitute(rng: &mut Rng, s: &str, i: usize, alphabet: &[u8]) -> String {
    let mut b = s.as_bytes().to_vec();
    let old = b[i].to_ascii_lowercase();
    let new = loop {
        let c = rng.pick(alphabet);
        if c.to_ascii_lowercase() != old {
            break c;
        }
    };
    b[i] = if s.as_bytes()[i].is_ascii_uppercase() { new.to_ascii_uppercase() } else { new };
    String::from_utf8(b).unwrap()
}

fn mutate_bytes(rng: &mut Rng, raw: &[u8]) -> Vec<u8> {
    let mut b = raw.to_vec();
    let n = b.len();
    let i = rng.below(n.max(1) as u64) as usize;
    match rng.below(7) {
        0 | 1 if n > 0 => b[i] = b[i].wrapping_add(1 + rng.below(255) as u8),
        2 if n > 0 => b[i] ^= 1 << rng.below(8),
        3 => b.insert(rng.upto(n), rng.next() as u8),
        4 if n > 0 => {
            b.remove(i);
        }
        5 => b.truncate(rng.upto(n)),
        _ => {
            let extra = rng.vec_upto(1, 8);
            if rng.chance(2) {
                b.extend(extra);
            } else {
                let j = rng.upto(n);
                b.splice(j..j, extra);
            }
        }
    }
    b
}

fn random_network(rng: &mut Rng) -> Network {
    if rng.chance(2) { Network::Mainnet } else { Network::Testnet }
}

fn other_network(n: Network) -> Network {
    match n {
        Network::Mainnet => Network::Testnet,
        Network::Testnet => Network::Mainnet,
    }
}

fn random_signing_key(rng: &mut Rng) -> SigningKey {
    loop {
        if let Ok(k) = SigningKey::from_slice(&rng.bytes::<32>()) {
            return k;
        }
    }
}

fn random_seed(rng: &mut Rng) -> Seed {
    Seed(Zeroizing::new(rng.bytes::<64>()))
}

#[test]
fn base58_round_trips_and_decodes_canonically() {
    run("base58_round_trips_and_decodes_canonically", 300, |rng| {
        let mut data = vec![0u8; rng.upto(4)];
        data.extend(rng.vec_upto(0, 80));
        let s = base58_encode(&data);
        assert_eq!(base58_decode(&s).unwrap(), data, "{s}");

        let payload = rng.vec_upto(0, 96);
        let s = base58check_encode(&payload);
        match base58check_decode(&s) {
            Ok(p) => assert_eq!(p, payload, "{s}"),
            Err(_) => assert!(payload.is_empty() || s.len() > 128, "{s} refused"),
        }

        let text = if rng.chance(2) { random_text(rng, 60) } else { mutate_text(rng, &s) };
        match base58_decode(&text) {
            Ok(bytes) => assert_eq!(base58_encode(&bytes), text),
            Err(_) => assert!(text.bytes().any(|c| !B58.contains(&c)), "{text:?} refused"),
        }
        if let Ok(p) = base58check_decode(&text) {
            assert_eq!(base58check_encode(&p), text);
        }
    });
}

const U256_MAX: &str = "115792089237316195423570985008687907853269984665640564039457584007913129639935";

fn strip_zeros(s: &str) -> &str {
    let t = s.trim_start_matches('0');
    if t.is_empty() { "0" } else { t }
}

#[test]
fn decimal_amounts_match_a_reference() {
    run("decimal_amounts_match_a_reference", 400, |rng| {
        let v = rng.scaled_u256();
        let d = u256::to_decimal(&v);
        assert_eq!(u256::parse_decimal(&d).unwrap(), v, "{d}");
        assert_eq!(strip_zeros(&d), d);
        assert_eq!(abi::decode_uint256(&v).unwrap(), d);
        let short = rng.upto(40);
        if short != 32 {
            assert!(abi::decode_uint256(&rng.vec(short)).is_err());
        }

        let mut s = match rng.below(3) {
            0 => (0..rng.upto(82)).map(|_| (b'0' + rng.below(10) as u8) as char).collect::<String>(),
            1 => {
                let mut m: Vec<u8> = U256_MAX.bytes().collect();
                let i = rng.below(m.len() as u64) as usize;
                m[i] = b'0' + rng.below(10) as u8;
                String::from_utf8(m).unwrap()
            }
            _ => format!("{}{d}", "0".repeat(rng.upto(4))),
        };
        if rng.chance(6) {
            s = mutate_text(rng, &s);
        }
        let digits = !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit());
        let value = strip_zeros(&s);
        let fits = value.len() < U256_MAX.len() || (value.len() == U256_MAX.len() && value <= U256_MAX);
        let want_ok = digits && s.len() <= 78 && fits;
        match u256::parse_decimal(&s) {
            Ok(n) => {
                assert!(want_ok, "{s:?} accepted");
                assert_eq!(u256::to_decimal(&n), value, "{s:?}");
            }
            Err(_) => assert!(!want_ok, "{s:?} refused"),
        }
    });
}

#[test]
fn ethereum_address_input() {
    run("ethereum_address_input", 400, |rng| {
        let a = rng.bytes::<20>();
        let cs = eth_address::to_checksum(&a);
        assert_eq!(eth_address::parse(&cs), Ok(a), "{cs}");
        let body = &cs[2..];
        assert_eq!(eth_address::parse(&format!("0x{}", body.to_lowercase())), Ok(a));
        assert_eq!(eth_address::parse(&format!("0x{}", body.to_uppercase())), Ok(a));

        let letters: Vec<usize> =
            cs.char_indices().skip(2).filter(|(_, c)| c.is_ascii_alphabetic()).map(|(i, _)| i).collect();
        if !letters.is_empty() {
            let i = rng.pick(&letters);
            let mut b = cs.clone().into_bytes();
            b[i] ^= 0x20;
            let flipped = String::from_utf8(b).unwrap();
            let h = &flipped[2..];
            let mixed = h.bytes().any(|c| c.is_ascii_lowercase()) && h.bytes().any(|c| c.is_ascii_uppercase());
            let want = if mixed { Err(CoreError::BadAddressChecksum) } else { Ok(a) };
            assert_eq!(eth_address::parse(&flipped), want, "{flipped}");
        }

        let text = if rng.chance(4) { random_text(rng, 50) } else { mutate_text(rng, &cs) };
        match eth_address::parse(&text) {
            Ok(b) => {
                assert_eq!(text.len(), 42, "{text:?}");
                assert_eq!(text[2..].to_lowercase(), hex_lower(&b), "{text:?}");
            }
            Err(_) => {
                let _ = eth_address::invalid_reason(&text);
            }
        }
    });
}

fn random_btc_address(rng: &mut Rng) -> BtcAddress {
    match rng.below(5) {
        0 => BtcAddress::P2pkh(rng.bytes()),
        1 => BtcAddress::P2sh(rng.bytes()),
        2 => BtcAddress::P2wpkh(rng.bytes()),
        3 => BtcAddress::P2wsh(rng.bytes()),
        _ => BtcAddress::P2tr(rng.bytes()),
    }
}

#[test]
fn bitcoin_address_input() {
    run("bitcoin_address_input", 300, |rng| {
        let net = random_network(rng);
        let addr = random_btc_address(rng);
        let s = addr.display(net);
        assert_eq!(BtcAddress::parse(net, &s), Ok(addr.clone()), "{s}");
        assert!(BtcAddress::parse(other_network(net), &s).is_err(), "{s} on the other network");
        assert_eq!(crate::btc::address::validate(net, &s), AddressCheck::Valid { normalized: s.clone() });

        let segwit = matches!(addr, BtcAddress::P2wpkh(_) | BtcAddress::P2wsh(_) | BtcAddress::P2tr(_));
        if segwit {
            assert_eq!(BtcAddress::parse(net, &s.to_uppercase()), Ok(addr.clone()), "{s} upper case");
            let sep = s.rfind('1').unwrap();
            let i = sep + 1 + rng.below((s.len() - sep - 1) as u64) as usize;
            let bad = substitute(rng, &s, i, BECH32);
            assert!(BtcAddress::parse(net, &bad).is_err(), "{bad} accepted");
        } else {
            let i = rng.below(s.len() as u64) as usize;
            let bad = substitute(rng, &s, i, B58);
            assert!(BtcAddress::parse(net, &bad).is_err(), "{bad} accepted");
        }

        let text = if rng.chance(4) { random_text(rng, 100) } else { mutate_text(rng, &s) };
        if let AddressCheck::Valid { normalized } = crate::btc::address::validate(net, &text) {
            assert_eq!(BtcAddress::parse(net, &normalized), BtcAddress::parse(net, &text), "{text:?}");
            assert_eq!(
                crate::btc::address::validate(net, &normalized),
                AddressCheck::Valid { normalized: normalized.clone() }
            );
        }

        let version = rng.below(17) as u8;
        let program = rng.vec_upto(0, 42);
        let hrp = crate::btc::address::hrp(net);
        let encoded = segwit_encode(hrp, version, &program);
        let len = program.len();
        let valid = (2..=40).contains(&len) && (version != 0 || len == 20 || len == 32);
        match segwit_decode(hrp, &encoded) {
            Ok(got) => {
                assert!(valid, "{encoded} accepted");
                assert_eq!(got, (version, program));
            }
            Err(_) => assert!(!valid, "{encoded} refused"),
        }
    });
}

#[test]
fn tron_address_input() {
    run("tron_address_input", 300, |rng| {
        let mut a = rng.bytes::<21>();
        a[0] = tron_address::PREFIX;
        let s = tron_address::encode(&a);
        assert_eq!(tron_address::parse(&s), Ok(a), "{s}");
        assert_eq!(tron_address::check(&s), AddressCheck::Valid { normalized: s.clone() });

        let i = 1 + rng.below(s.len() as u64 - 1) as usize;
        let bad = substitute(rng, &s, i, B58);
        assert!(tron_address::parse(&bad).is_err(), "{bad} accepted");

        let text = if rng.chance(4) { random_text(rng, 40) } else { mutate_text(rng, &s) };
        match tron_address::check(&text) {
            AddressCheck::Valid { normalized } => {
                assert_eq!(normalized, text, "accepted text is not canonical");
                assert_eq!(tron_address::encode(&tron_address::parse(&text).unwrap()), text);
            }
            AddressCheck::BadChecksum => {
                assert_eq!(tron_address::parse(&text), Err(CoreError::BadAddressChecksum));
            }
            AddressCheck::Invalid { .. } => {}
        }
    });
}

const CHAINS: [ChainId; 4] = [ChainId::Eth, ChainId::Btc, ChainId::Tron, ChainId::Solana];

fn random_address_for(rng: &mut Rng, chain: ChainId, net: Network) -> String {
    match chain {
        ChainId::Eth | ChainId::Bnb => eth_address::to_checksum(&rng.bytes::<20>()),
        ChainId::Btc => random_btc_address(rng).display(net),
        ChainId::Tron => {
            let mut a = rng.bytes::<21>();
            a[0] = tron_address::PREFIX;
            tron_address::encode(&a)
        }
        ChainId::Solana => {
            let key = ed25519_dalek::SigningKey::from_bytes(&rng.bytes::<32>());
            base58_encode(&key.verifying_key().to_bytes())
        }
    }
}

#[test]
fn every_chain_validates_pasted_text() {
    run("every_chain_validates_pasted_text", 300, |rng| {
        let net = random_network(rng);
        let origin = rng.pick(&CHAINS);
        let addr = random_address_for(rng, origin, net);

        for chain in CHAINS {
            let check = ffi::validate_address(chain, net, addr.clone());
            if chain == origin {
                assert_eq!(check, AddressCheck::Valid { normalized: addr.clone() }, "{chain:?} {addr}");
            } else {
                assert!(!matches!(check, AddressCheck::Valid { .. }), "{addr} of {origin:?} valid on {chain:?}");
            }
        }
        if origin == ChainId::Btc {
            let other = ffi::validate_address(ChainId::Btc, other_network(net), addr.clone());
            assert!(!matches!(other, AddressCheck::Valid { .. }), "{addr} valid on both networks");
        }

        let mut text = addr;
        for _ in 0..1 + rng.upto(2) {
            text = mutate_text(rng, &text);
        }
        if rng.chance(5) {
            text = random_text(rng, 64);
        }
        for chain in CHAINS {
            if let AddressCheck::Valid { normalized } = ffi::validate_address(chain, net, text.clone()) {
                assert!(!normalized.is_empty() && !normalized.contains(char::is_whitespace), "{chain:?} {text:?}");
                assert_eq!(
                    ffi::validate_address(chain, net, normalized.clone()),
                    AddressCheck::Valid { normalized: normalized.clone() },
                    "{chain:?} {text:?}"
                );
            }
        }
    });
}

fn reference_entropy(indices: &[u16]) -> Option<Vec<u8>> {
    use sha2::{Digest, Sha256};
    let count = indices.len();
    if !(12..=24).contains(&count) || !count.is_multiple_of(3) || indices.iter().any(|&i| i >= 2048) {
        return None;
    }
    let bits: Vec<u8> = indices.iter().flat_map(|&w| (0..11).rev().map(move |k| ((w >> k) & 1) as u8)).collect();
    let cs = count / 3;
    let ent_bits = count * 11 - cs;
    let entropy: Vec<u8> = bits[..ent_bits].chunks(8).map(|c| c.iter().fold(0u8, |acc, &b| (acc << 1) | b)).collect();
    let hash = Sha256::digest(&entropy);
    let want: Vec<u8> = (0..cs).map(|i| (hash[i / 8] >> (7 - i % 8)) & 1).collect();
    (bits[ent_bits..] == want[..]).then_some(entropy)
}

#[test]
fn phrases_match_an_independent_reference() {
    run("phrases_match_an_independent_reference", 300, |rng| {
        let count = if rng.chance(4) { rng.upto(27) } else { rng.pick(&[12usize, 15, 18, 21, 24]) };
        let mut indices: Vec<u16> = (0..count).map(|_| rng.below(2048) as u16).collect();
        if count > 0 && rng.chance(10) {
            let i = rng.below(count as u64) as usize;
            indices[i] = 2048 + rng.below(63_488) as u16;
        }
        let got = mnemonic::indices_to_entropy_any(&indices);
        match reference_entropy(&indices) {
            Some(e) => assert!(got.is_ok_and(|g| *g == e), "accepted by the reference only"),
            None => assert!(got.is_err(), "refused by the reference only"),
        }

        let len = rng.pick(&[16usize, 20, 24, 28, 32]);
        let entropy = rng.vec(len);
        let idx = mnemonic::entropy_to_indices_any(&entropy).unwrap();
        assert!(mnemonic::indices_to_entropy_any(&idx).is_ok_and(|e| *e == entropy), "words back to entropy");
        let words = mnemonic::wordlist();
        let mut parts: Vec<String> = idx
            .iter()
            .map(|&i| {
                let w = words[i as usize];
                match rng.below(4) {
                    0 => w.to_uppercase(),
                    1 => w[..1].to_uppercase() + &w[1..],
                    _ => w.to_owned(),
                }
            })
            .collect();
        let sep = |rng: &mut Rng| ["  ", "\t", "\n", "\r\n", " \u{a0}", " "][rng.below(6) as usize].to_owned();
        let product = len == 16 || len == 32;
        let mut phrase = sep(rng) + &parts.join(&sep(rng)) + &sep(rng);
        let parsed = mnemonic::phrase_to_entropy(&phrase);
        assert_eq!(parsed.is_ok(), product, "word count rule");
        if product {
            assert!(parsed.is_ok_and(|e| *e == entropy), "phrase back to entropy");
            let i = rng.below(parts.len() as u64) as usize;
            parts[i] = format!("{}{}", parts[i], rng.below(10));
            phrase = parts.join(" ");
            assert_eq!(
                mnemonic::phrase_to_entropy(&phrase).map(|_| ()),
                Err(CoreError::InvalidPhrase { position: i as u32 })
            );
        }

        let _ = mnemonic::phrase_to_entropy(&random_text(rng, 200));
        let _ = Wallet::from_word_indices(rng.vec_upto(0, 52));
    });
}

#[test]
fn vault_seed_files_refuse_every_change() {
    run("vault_seed_files_refuse_every_change", 100, |rng| {
        let key = MasterKey::from_wrap(rng.vec(48)).unwrap();
        let len = if rng.chance(2) { 16 } else { 32 };
        let wallet = Wallet::from_entropy(rng.vec(len)).unwrap();
        let vault_id = rng.next();
        let blob = key.seal_wallet(vault_id, wallet.clone()).unwrap();
        let opened = key.open_wallet(vault_id, blob.clone()).unwrap();
        assert!(vault::wallet_same(opened, wallet), "sealed wallet did not open to itself");
        assert_eq!(vault::seed_blob_key_id(blob.clone()), Ok(key.id()));

        for _ in 0..4 {
            let bad = mutate_bytes(rng, &blob);
            if bad != blob {
                assert!(key.open_wallet(vault_id, bad).is_err(), "changed seed file opened");
            }
        }
        assert!(key.open_wallet(vault_id ^ (1 << rng.below(64)), blob.clone()).is_err(), "other vault id");
        let mut other = key.bytes_for_wrap();
        let i = 16 + rng.below(32) as usize;
        other[i] = other[i].wrapping_add(1 + rng.below(255) as u8);
        assert!(MasterKey::from_wrap(other).unwrap().open_wallet(vault_id, blob).is_err(), "other key");

        let len = if rng.chance(2) { rng.pick(&[0usize, 1, 18, 58, 106, 122]) } else { rng.upto(160) };
        let mut junk = rng.vec(len);
        if !junk.is_empty() && rng.chance(2) {
            junk[0] = rng.pick(b"PS");
        }
        if junk.len() > 1 && rng.chance(2) {
            junk[1] = 1;
        }
        let _ = vault::seed_blob_key_id(junk.clone());
        let _ = vault::pin_wrap_key_id(junk.clone());
        let _ = vault::pin_wrap_params(junk.clone());
        let _ = MasterKey::from_wrap(junk.clone());
        let _ = key.open_wallet(vault_id, junk);
    });
}

fn random_utxos(rng: &mut Rng) -> Vec<btc_tx::Utxo> {
    let count = match rng.below(40) {
        0 => 1_400 + rng.upto(200),
        1..=4 => rng.upto(60),
        _ => rng.upto(12),
    };
    let mut utxos: Vec<btc_tx::Utxo> = (0..count)
        .map(|_| btc_tx::Utxo {
            txid: rng.bytes(),
            vout: rng.below(4) as u32,
            value: match rng.below(6) {
                0 => 1 + rng.below(1_000),
                1 => 250 + rng.below(500),
                2 | 3 => 1_000 + rng.below(100_000_000),
                4 => rng.below(btc_tx::MAX_MONEY / 2),
                _ => btc_tx::MAX_MONEY - rng.below(3) + 1,
            },
            change: rng.below(2) as u32,
            index: rng.below(100) as u32,
        })
        .collect();
    if !utxos.is_empty() && rng.chance(20) {
        let dup = utxos[rng.below(utxos.len() as u64) as usize].clone();
        utxos.push(dup);
    }
    utxos
}

#[test]
fn bitcoin_coin_choice_passes_the_signing_check() {
    run("bitcoin_coin_choice_passes_the_signing_check", 300, |rng| {
        let utxos = random_utxos(rng);
        let to = random_btc_address(rng);
        let total: u128 = utxos.iter().map(|u| u.value as u128).sum();
        let fee_rate = match rng.below(8) {
            0 => rng.pick(&[0, 1, btc_tx::MAX_FEE_RATE_SAT_VB, btc_tx::MAX_FEE_RATE_SAT_VB + 1]),
            1 => rng.below(btc_tx::MAX_FEE_RATE_SAT_VB + 100),
            _ => 1 + rng.below(60),
        };
        let all_in_fee = |change: bool| {
            let vb = 11 + 68 * utxos.len() as u64 + to.output_vbytes() + if change { 31 } else { 0 };
            vb.saturating_mul(fee_rate)
        };
        let amount = match rng.below(7) {
            0 => None,
            1 => Some(rng.below(1_000)),
            2 => Some((total as u64).saturating_sub(rng.below(100_000))),
            3 | 4 => {
                let fee = all_in_fee(rng.chance(2));
                Some((total as u64).saturating_sub(fee).saturating_sub(rng.below(2 * btc_tx::CHANGE_DUST + 100)))
            }
            _ => Some(rng.below((total as u64).max(1))),
        };
        let at = format!("{} coins, total {total}, amount {amount:?}, rate {fee_rate}, to {to:?}", utxos.len());
        let Ok(plan) = btc_tx::plan(&utxos, &to, amount, fee_rate) else {
            if fee_rate == 0 || fee_rate > btc_tx::MAX_FEE_RATE_SAT_VB {
                assert_eq!(btc_tx::plan(&utxos, &to, amount, fee_rate), Err(CoreError::FeeTooHigh), "{at}");
            }
            return;
        };
        assert!((1..=btc_tx::MAX_FEE_RATE_SAT_VB).contains(&fee_rate), "{at}");
        let spent: u128 = plan.inputs.iter().map(|u| u.value as u128).sum();
        assert_eq!(spent, plan.amount as u128 + plan.fee as u128 + plan.change as u128, "{at}");
        assert!(plan.change == 0 || plan.change >= btc_tx::CHANGE_DUST, "{at}");
        assert!(plan.fee >= plan.vbytes * fee_rate && plan.fee <= btc_tx::MAX_FEE_SAT, "{at}");
        assert!(plan.amount >= to.dust_limit(), "{at}");
        assert!(plan.vbytes <= btc_tx::MAX_STANDARD_VB, "{at}");
        match amount {
            Some(a) => assert_eq!(plan.amount, a, "{at}"),
            None => assert_eq!(plan.change, 0, "{at}"),
        }
        let mut seen = std::collections::HashSet::new();
        assert!(plan.inputs.iter().all(|u| seen.insert((u.txid, u.vout)) && utxos.contains(u)), "{at}");

        assert_eq!(btc_tx::check(&plan.inputs, &to, plan.amount, plan.fee, plan.change), Ok(plan.clone()), "{at}");
        assert!(btc_tx::check(&plan.inputs, &to, plan.amount, plan.fee + 1, plan.change).is_err(), "{at}");
        assert!(btc_tx::check(&plan.inputs, &to, plan.amount + 1, plan.fee, plan.change).is_err(), "{at}");
    });
}

fn eth_items(tx: &Eip1559Tx, y: u64, r: &[u8; 32], s: &[u8; 32]) -> Vec<Vec<u8>> {
    let item = |f: &dyn Fn(&mut Vec<u8>)| {
        let mut out = Vec::new();
        f(&mut out);
        out
    };
    vec![
        item(&|o| rlp::u64(tx.chain_id, o)),
        item(&|o| rlp::u64(tx.nonce, o)),
        item(&|o| rlp::uint(&tx.max_priority_fee_per_gas, o)),
        item(&|o| rlp::uint(&tx.max_fee_per_gas, o)),
        item(&|o| rlp::u64(tx.gas_limit, o)),
        item(&|o| rlp::bytes(&tx.to, o)),
        item(&|o| rlp::uint(&tx.value, o)),
        item(&|o| rlp::bytes(&tx.data, o)),
        item(&|o| rlp::list(&[], o)),
        item(&|o| rlp::u64(y, o)),
        item(&|o| rlp::uint(r, o)),
        item(&|o| rlp::uint(s, o)),
    ]
}

fn eth_envelope(items: &[Vec<u8>]) -> Vec<u8> {
    let mut out = vec![0x02];
    rlp::list(&items.concat(), &mut out);
    out
}

fn eth_reencode(d: &eth_verify::Decoded) -> Vec<u8> {
    let tx = Eip1559Tx {
        chain_id: d.chain_id,
        nonce: d.nonce,
        max_priority_fee_per_gas: d.max_priority_fee_per_gas,
        max_fee_per_gas: d.max_fee_per_gas,
        gas_limit: d.gas_limit,
        to: d.to,
        value: d.value,
        data: d.data.clone(),
    };
    eth_envelope(&eth_items(&tx, d.y_parity as u64, &d.r, &d.s))
}

fn random_rlp(rng: &mut Rng, depth: u32) -> Vec<u8> {
    let mut out = Vec::new();
    match rng.below(if depth > 2 { 4 } else { 6 }) {
        0 => {
            let b = rng.next() as u8;
            if b < 0x80 && rng.chance(4) { out.extend([0x81, b]) } else { rlp::bytes(&[b], &mut out) }
        }
        1 => rlp::bytes(&rng.vec_upto(0, 55), &mut out),
        2 => rlp::bytes(&rng.vec_upto(56, 200), &mut out),
        3 => {
            let body = rng.vec_upto(0, 60);
            if rng.chance(2) {
                out.extend([0xb8, body.len() as u8]);
            } else {
                out.extend([0xb9, 0x00, body.len() as u8]);
            }
            out.extend(body);
        }
        _ => {
            let items: Vec<u8> = (0..rng.upto(13)).flat_map(|_| random_rlp(rng, depth + 1)).collect();
            rlp::list(&items, &mut out);
        }
    }
    out
}

fn random_eth_tx(rng: &mut Rng) -> Eip1559Tx {
    let data_len = match rng.below(5) {
        0 => 0,
        1 => 1,
        2 => 68,
        3 => rng.pick(&[54usize, 55, 56, 57, 255, 256]),
        _ => rng.upto(600),
    };
    Eip1559Tx {
        chain_id: match rng.below(3) {
            0 => crate::eth::MAINNET_CHAIN_ID,
            1 => crate::eth::SEPOLIA_CHAIN_ID,
            _ => rng.scaled_u64(),
        },
        nonce: rng.scaled_u64(),
        max_priority_fee_per_gas: rng.scaled_u256(),
        max_fee_per_gas: rng.scaled_u256(),
        gas_limit: rng.scaled_u64(),
        to: rng.bytes(),
        value: rng.scaled_u256(),
        data: rng.vec(data_len),
    }
}

#[test]
fn ethereum_signed_bytes_decode_strictly() {
    run("ethereum_signed_bytes_decode_strictly", 200, |rng| {
        let tx = random_eth_tx(rng);
        let key = random_signing_key(rng);
        let signed = tx.sign(&key).unwrap();
        let d = eth_verify::decode_signed(&signed.raw).unwrap();
        assert_eq!(
            (d.chain_id, d.nonce, d.max_priority_fee_per_gas, d.max_fee_per_gas, d.gas_limit),
            (tx.chain_id, tx.nonce, tx.max_priority_fee_per_gas, tx.max_fee_per_gas, tx.gas_limit)
        );
        assert_eq!((d.to, d.value, &d.data), (tx.to, tx.value, &tx.data));
        assert_eq!(d.signing_hash, tx.signing_hash());
        assert_eq!(eth_verify::recover_from(&d), Ok(eth_address::from_verifying_key(key.verifying_key())));
        assert_eq!(eth_reencode(&d), signed.raw);

        let mut items = eth_items(&tx, d.y_parity as u64, &d.r, &d.s);
        for k in 0..10 {
            let raw = if k < 6 {
                mutate_bytes(rng, &signed.raw)
            } else {
                match rng.below(4) {
                    0 if !items.is_empty() => {
                        let i = rng.below(items.len() as u64) as usize;
                        items[i] = random_rlp(rng, 1);
                    }
                    1 if !items.is_empty() => {
                        let i = rng.below(items.len() as u64) as usize;
                        items.remove(i);
                    }
                    2 => {
                        let i = rng.upto(items.len());
                        items.insert(i, random_rlp(rng, 1));
                    }
                    _ => items = eth_items(&tx, d.y_parity as u64, &d.r, &d.s),
                }
                eth_envelope(&items)
            };
            if let Ok(d2) = eth_verify::decode_signed(&raw) {
                assert_eq!(eth_reencode(&d2), raw, "accepted bytes are not canonical");
                assert!(raw == signed.raw || d2 != d, "two encodings of one transaction");
                let _ = eth_verify::recover_from(&d2);
            }
        }
        let mut junk = vec![0x02];
        junk.extend(random_rlp(rng, 0));
        if let Ok(d3) = eth_verify::decode_signed(&junk) {
            assert_eq!(eth_reencode(&d3), junk, "accepted bytes are not canonical");
        }
    });
}

fn proto_reencode(fields: &[Field<'_>]) -> Vec<u8> {
    let mut out = Vec::new();
    for f in fields {
        match f.value {
            Value::Varint(v) => {
                put_varint(&mut out, f.number << 3);
                put_varint(&mut out, v);
            }
            Value::Bytes(b) => {
                put_varint(&mut out, (f.number << 3) | 2);
                put_varint(&mut out, b.len() as u64);
                out.extend_from_slice(b);
            }
        }
    }
    out
}

fn random_proto(rng: &mut Rng, depth: u32) -> Vec<u8> {
    let mut out = Vec::new();
    for _ in 0..rng.upto(6) {
        let number = match rng.below(6) {
            0 => rng.next() >> rng.below(64),
            _ => rng.pick(&[1u64, 2, 3, 4, 8, 11, 14, 18]),
        };
        let wire = if rng.chance(10) { rng.pick(&[1u64, 3, 4, 5, 6, 7]) } else { rng.pick(&[0u64, 2]) };
        put_varint(&mut out, number.wrapping_shl(3) | wire);
        match wire {
            0 => {
                put_varint(&mut out, rng.scaled_u64());
                if rng.chance(12) {
                    let last = out.len() - 1;
                    out[last] |= 0x80;
                    out.push(0);
                }
            }
            2 => {
                let body = if depth < 2 && rng.chance(2) { random_proto(rng, depth + 1) } else { rng.vec_upto(0, 40) };
                let len = if rng.chance(12) { body.len() as u64 + 1 + rng.below(4) } else { body.len() as u64 };
                put_varint(&mut out, len);
                out.extend(body);
            }
            _ => out.extend(rng.vec_upto(0, 8)),
        }
    }
    out
}

fn random_tron_plan(rng: &mut Rng, seed: &Seed, network: Network, account: u32) -> TronPlan {
    let from = tron_address::encode(&Tron::account_pub(seed, network, account).unwrap());
    let mut to = rng.bytes::<21>();
    to[0] = tron_address::PREFIX;
    let token = rng.chance(2);
    let num = rng.below(1 << 40);
    let timestamp = 1_500_000_000_000 + rng.below(1 << 40);
    TronPlan {
        from,
        to: tron_address::encode(&to),
        amount: 1 + rng.below(i64::MAX as u64),
        token: token.then(|| tron_address::encode(&tron::known_tokens(network)[0])),
        fee_limit_sun: if token { 1 + rng.below(tron::MAX_FEE_LIMIT_SUN) } else { 0 },
        ref_block_num: num,
        ref_block_id: format!("{num:016x}{}", hex_lower(&rng.bytes::<24>())),
        timestamp_ms: timestamp,
        expiration_ms: timestamp + 1 + rng.below(tron::MAX_VALIDITY_MS),
    }
}

#[test]
fn tron_signed_bytes_decode_strictly() {
    run("tron_signed_bytes_decode_strictly", 100, |rng| {
        let seed = random_seed(rng);
        let network = random_network(rng);
        let account = rng.below(4) as u32;
        let plan = random_tron_plan(rng, &seed, network, account);
        let signed = Tron::sign(&seed, network, account, &plan).unwrap();
        let d = tron_verify::decode_signed(&signed.raw).unwrap();
        assert_eq!(hex_lower(&d.txid), signed.id);
        assert_eq!(tron_verify::recover_from(&d).map(|a| tron_address::encode(&a)), Ok(plan.from.clone()));

        for _ in 0..10 {
            let raw = mutate_bytes(rng, &signed.raw);
            if let Ok(d2) = tron_verify::decode_signed(&raw) {
                assert!(raw == signed.raw || d2 != d, "two encodings of one transaction");
                let _ = tron_verify::recover_from(&d2);
            }
            let _ = Tron::verify(network, &plan, &signed.id, &raw);
        }

        let msg = if rng.chance(2) { random_proto(rng, 0) } else { mutate_bytes(rng, &signed.raw) };
        if let Ok(fields) = read_fields(&msg) {
            assert_eq!(proto_reencode(&fields), msg, "accepted protobuf is not canonical");
        }
        let _ = tron_verify::decode_signed(&msg);
    });
}

#[test]
fn account_keys_round_trip_and_refuse_changes() {
    run("account_keys_round_trip_and_refuse_changes", 60, |rng| {
        let seed = random_seed(rng);
        let net = random_network(rng);
        let account = rng.below(1 << 31) as u32;
        let apub = AccountPub::from_seed(&seed, net, account).unwrap();
        let s = apub.encode();
        assert_eq!(AccountPub::parse(net, &s), Ok(apub.clone()), "{s}");
        assert!(AccountPub::parse(other_network(net), &s).is_err(), "{s} on the other network");

        let (change, index) = (rng.below(2) as u32, rng.below(1 << 31) as u32);
        let pubkey = apub.pubkey(change, index).unwrap();
        let want = crate::btc::address::p2wpkh(net, &pubkey);
        assert_eq!(ffi::btc_address(net, s.clone(), change, index), Ok(want));
        assert!(apub.pubkey(2 + rng.below(100) as u32, index).is_err());

        let i = rng.below(s.len() as u64) as usize;
        let bad = substitute(rng, &s, i, B58);
        assert!(AccountPub::parse(net, &bad).is_err(), "{bad} accepted");

        let mut p = base58check_decode(&s).unwrap();
        let (from, to) = rng.pick(&[(4usize, 5usize), (5, 9), (9, 13), (13, 45), (45, 78)]);
        for b in &mut p[from..to] {
            *b = rng.next() as u8;
        }
        let _ = AccountPub::parse(net, &base58check_encode(&p));
        let _ = AccountPub::parse(net, &mutate_text(rng, &s));
    });
}

#[test]
fn cases_are_reproducible_and_independent() {
    let draw = |seed, name, case| {
        let mut r = Rng::for_case(seed, name, case);
        (r.next(), r.next())
    };
    assert_eq!(draw(1, "a", 0), draw(1, "a", 0));
    assert_ne!(draw(1, "a", 0), draw(1, "a", 1));
    assert_ne!(draw(1, "a", 0), draw(1, "b", 0));
    assert_ne!(draw(1, "a", 0), draw(2, "a", 0));
}
