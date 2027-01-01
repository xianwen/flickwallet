use crate::btc::address::Address as BtcAddress;
use crate::btc::xpub::AccountPub;
use crate::chain::{AddressCheck, ChainId, Network};
use crate::codec::{base58_decode, base58check_decode};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WatchKind {
    Address,
    AccountKey,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WatchRefusal {
    Secret,
    WrongNetwork,
    UnsupportedKey,
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum WatchParse {
    Target {
        chain: ChainId,
        kind: WatchKind,
        value: String,
    },
    Refused {
        reason: WatchRefusal,
    },
}

const XPUB: [u8; 4] = [0x04, 0x88, 0xB2, 0x1E];
const YPUB: [u8; 4] = [0x04, 0x9D, 0x7C, 0xB2];
const ZPUB: [u8; 4] = [0x04, 0xB2, 0x47, 0x46];
const YPUB_MULTI: [u8; 4] = [0x02, 0x95, 0xB4, 0x3F];
const ZPUB_MULTI: [u8; 4] = [0x02, 0xAA, 0x7E, 0xD3];
const TPUB: [u8; 4] = [0x04, 0x35, 0x87, 0xCF];
const UPUB: [u8; 4] = [0x04, 0x4A, 0x52, 0x62];
const VPUB: [u8; 4] = [0x04, 0x5F, 0x1C, 0xF6];
const UPUB_MULTI: [u8; 4] = [0x02, 0x42, 0x89, 0xEF];
const VPUB_MULTI: [u8; 4] = [0x02, 0x57, 0x54, 0x83];

fn xpub_network(version: &[u8]) -> Option<Network> {
    let v: [u8; 4] = version.try_into().ok()?;
    if [XPUB, YPUB, ZPUB, YPUB_MULTI, ZPUB_MULTI].contains(&v) {
        Some(Network::Mainnet)
    } else if [TPUB, UPUB, VPUB, UPUB_MULTI, VPUB_MULTI].contains(&v) {
        Some(Network::Testnet)
    } else {
        None
    }
}

fn other(network: Network) -> Network {
    match network {
        Network::Mainnet => Network::Testnet,
        Network::Testnet => Network::Mainnet,
    }
}

fn is_base58(c: char) -> bool {
    c.is_ascii_alphanumeric() && !matches!(c, '0' | 'O' | 'I' | 'l')
}

fn is_extended_private(payload: &[u8]) -> bool {
    payload.len() == 78 && payload.get(45) == Some(&0)
}

fn is_wif(payload: &[u8]) -> bool {
    matches!(payload.first(), Some(0x80 | 0xEF))
        && (payload.len() == 33 || (payload.len() == 34 && payload.last() == Some(&0x01)))
}

fn is_secret(text: &str) -> bool {
    let words: Vec<&str> = text.split_whitespace().collect();
    if words.len() >= 12 {
        let known = words.iter().filter(|w| bip39::Language::English.find_word(&w.to_lowercase()).is_some()).count();
        if known.saturating_add(2) >= words.len() {
            return true;
        }
    }
    for run in text.split(|c: char| !is_base58(c)) {
        if run.len() >= 50
            && let Ok(p) = base58check_decode(run)
            && (is_extended_private(&p) || is_wif(&p))
        {
            return true;
        }
        if (86..=90).contains(&run.len()) && base58_decode(run).is_ok_and(|b| b.len() == 64) {
            return true;
        }
    }
    let hex = text.strip_prefix("0x").or_else(|| text.strip_prefix("0X")).unwrap_or(text);
    if hex.len() == 64 && hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return true;
    }
    if let Some(inner) = text.strip_prefix('[').and_then(|t| t.strip_suffix(']')) {
        let numbers = inner.split(',').map(str::trim);
        if inner.split(',').count() == 64 && numbers.clone().all(|n| n.parse::<u8>().is_ok()) {
            return true;
        }
    }
    false
}

fn strip_bitcoin_uri(text: &str) -> &str {
    let lower = text.get(..8).map(str::to_ascii_lowercase);
    match (lower.as_deref(), text.get(8..)) {
        (Some("bitcoin:"), Some(rest)) => rest.split('?').next().unwrap_or(rest),
        _ => text,
    }
}

fn target(chain: ChainId, kind: WatchKind, value: String) -> WatchParse {
    WatchParse::Target { chain, kind, value }
}

fn refused(reason: WatchRefusal) -> WatchParse {
    WatchParse::Refused { reason }
}

fn parse_bitcoin(network: Network, text: &str) -> Option<WatchParse> {
    if let Ok(a) = BtcAddress::parse(network, text) {
        return Some(target(ChainId::Btc, WatchKind::Address, a.display(network)));
    }
    if BtcAddress::parse(other(network), text).is_ok() {
        return Some(refused(WatchRefusal::WrongNetwork));
    }
    let payload = base58check_decode(text).ok().filter(|p| p.len() == 78)?;
    let key_network = xpub_network(payload.get(..4)?)?;
    if key_network != network {
        return Some(refused(WatchRefusal::WrongNetwork));
    }
    Some(match AccountPub::parse(network, text) {
        Ok(key) => target(ChainId::Btc, WatchKind::AccountKey, key.encode()),
        Err(_) => refused(WatchRefusal::UnsupportedKey),
    })
}

fn valid(check: AddressCheck) -> Option<String> {
    match check {
        AddressCheck::Valid { normalized } => Some(normalized),
        _ => None,
    }
}

#[uniffi::export]
pub fn parse_watch(network: Network, text: String) -> WatchParse {
    parse(network, &text)
}

pub fn parse(network: Network, text: &str) -> WatchParse {
    let text = text.trim();
    if text.is_empty() {
        return refused(WatchRefusal::Unknown);
    }
    if is_secret(text) {
        return refused(WatchRefusal::Secret);
    }
    let bare = strip_bitcoin_uri(text);
    if let Some(answer) = parse_bitcoin(network, bare) {
        return answer;
    }
    if text.contains('(') && text.contains(')') {
        return refused(WatchRefusal::UnsupportedKey);
    }
    if text.len() == 42 && text.starts_with("0x") {
        return match valid(crate::ffi::validate_address(ChainId::Eth, network, text.to_owned())) {
            Some(v) => target(ChainId::Eth, WatchKind::Address, v),
            None => refused(WatchRefusal::Unknown),
        };
    }
    if text.starts_with('T')
        && let Some(v) = valid(crate::ffi::validate_address(ChainId::Tron, network, text.to_owned()))
    {
        return target(ChainId::Tron, WatchKind::Address, v);
    }
    if let Some(v) = valid(crate::ffi::validate_address(ChainId::Solana, network, text.to_owned())) {
        return target(ChainId::Solana, WatchKind::Address, v);
    }
    refused(WatchRefusal::Unknown)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn secret_never_parses_as_anything_else() {
        let phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";
        assert_eq!(parse(Network::Mainnet, phrase), refused(WatchRefusal::Secret));
        let typo = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abuot";
        assert_eq!(parse(Network::Mainnet, typo), refused(WatchRefusal::Secret));
        assert_eq!(parse(Network::Mainnet, &"ab".repeat(32)), refused(WatchRefusal::Secret));
    }

    #[test]
    fn bitcoin_uri_is_its_address() {
        assert_eq!(
            parse(Network::Mainnet, "bitcoin:BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4?amount=0.1"),
            target(ChainId::Btc, WatchKind::Address, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4".to_owned())
        );
    }
}
