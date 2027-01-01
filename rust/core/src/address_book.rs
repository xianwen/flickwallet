use crate::chain::{AddressCheck, ChainId, Network};
use crate::ffi::validate_address;

pub const NAME_MAX: u32 = 40;

pub const EDGE: usize = 4;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum BookAddress {
    Valid { display: String, identity: String },
    Empty,
    BadChecksum,
    Invalid { reason: String },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum BookName {
    Valid {
        name: String,
    },
    Empty,
    TooLong {
        max: u32,
    },
    HiddenCharacter,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum BookMatch {
    New,
    Same { index: u32 },
    LookAlike { index: u32, differing: Vec<u32> },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PaymentDirection {
    Out,
    In,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PaymentStatus {
    Signed,
    Pending,
    Unseen,
    Confirmed,
    Final,
    Rejected,
    Failed,
    Superseded,
    Replaced,
    Reorged,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PaymentSigner {
    SignedHere,
    Wallet,
    Other,
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PaymentKind {
    Transfer,
    Internal,
    Data,
    Placeholder,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PaymentEvidence {
    pub chain: ChainId,
    pub network: Network,
    pub direction: PaymentDirection,
    pub status: PaymentStatus,
    pub amount: String,
    pub signer: PaymentSigner,
    pub kind: PaymentKind,
    pub destinations: Vec<String>,
    pub own_addresses: Vec<String>,
    pub owner_resolved: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SaveRefusal {
    Received,
    NotConfirmed,
    Failed,
    Replaced,
    Reorged,
    NotAuthorized,
    SignerUnknown,
    Internal,
    DataOnly,
    Placeholder,
    NotPositive,
    OwnerUnresolved,
    InvalidDestination,
    SelfTransfer,
    SeveralRecipients,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SaveDecision {
    Allowed {
        display: String,
        identity: String,
    },
    Refused {
        reason: SaveRefusal,
    },
}

fn folds(chain: ChainId, display: &str) -> bool {
    match chain {
        ChainId::Eth | ChainId::Bnb => true,
        ChainId::Btc => bech32(display),
        ChainId::Tron | ChainId::Solana => false,
    }
}

fn bech32(a: &str) -> bool {
    let l = a.to_ascii_lowercase();
    ["bcrt1", "bc1", "tb1"].iter().any(|p| l.starts_with(p))
}

fn skip(chain: ChainId, display: &str) -> usize {
    match chain {
        ChainId::Eth | ChainId::Bnb => 2,
        ChainId::Tron => 1,
        ChainId::Solana => 0,
        ChainId::Btc => {
            let l = display.to_ascii_lowercase();
            ["bcrt1", "bc1", "tb1"].iter().find(|p| l.starts_with(**p)).map_or(1, |p| p.len().saturating_add(1))
        }
    }
}

fn identity_of(chain: ChainId, display: &str) -> String {
    if folds(chain, display) { display.to_lowercase() } else { display.to_owned() }
}

fn edges(chain: ChainId, identity: &str) -> Option<(String, String)> {
    let rest: Vec<char> = identity.chars().skip(skip(chain, identity)).collect();
    if rest.len() < EDGE.saturating_mul(2) {
        return None;
    }
    let head: String = rest.iter().take(EDGE).collect();
    let tail: String = rest.iter().skip(rest.len().saturating_sub(EDGE)).collect();
    Some((head, tail))
}

#[uniffi::export]
pub fn book_check_address(chain: ChainId, network: Network, input: String) -> BookAddress {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return BookAddress::Empty;
    }
    match validate_address(chain, network, trimmed.to_owned()) {
        AddressCheck::Valid { normalized } => {
            let identity = identity_of(chain, &normalized);
            BookAddress::Valid { display: normalized, identity }
        }
        AddressCheck::BadChecksum => BookAddress::BadChecksum,
        AddressCheck::Invalid { reason } => BookAddress::Invalid { reason },
    }
}

fn hidden(c: char) -> bool {
    c.is_control()
        || matches!(c, '\u{200B}'..='\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2060}'..='\u{2064}' | '\u{2066}'..='\u{2069}' | '\u{FEFF}')
}

#[uniffi::export]
pub fn book_check_name(input: String) -> BookName {
    let name = input.trim();
    if name.is_empty() {
        return BookName::Empty;
    }
    if name.chars().any(hidden) {
        return BookName::HiddenCharacter;
    }
    if name.chars().count() > NAME_MAX as usize {
        return BookName::TooLong { max: NAME_MAX };
    }
    BookName::Valid { name: name.to_owned() }
}

fn differing(a: &str, b: &str) -> Vec<u32> {
    let x: Vec<char> = a.chars().collect();
    let y: Vec<char> = b.chars().collect();
    x.iter().enumerate().filter(|(i, c)| y.get(*i) != Some(*c)).filter_map(|(i, _)| u32::try_from(i).ok()).collect()
}

#[uniffi::export]
pub fn book_match(chain: ChainId, candidate: String, saved: Vec<String>) -> BookMatch {
    let id = identity_of(chain, &candidate);
    let indexed = || saved.iter().enumerate().filter_map(|(i, s)| u32::try_from(i).ok().map(|i| (i, s)));
    if let Some((index, _)) = indexed().find(|(_, s)| identity_of(chain, s) == id) {
        return BookMatch::Same { index };
    }
    let Some(key) = edges(chain, &id) else { return BookMatch::New };
    for (index, s) in indexed() {
        let other = identity_of(chain, s);
        if edges(chain, &other).as_ref() == Some(&key) {
            return BookMatch::LookAlike { index, differing: differing(&id, &other) };
        }
    }
    BookMatch::New
}

#[uniffi::export]
pub fn book_compatible(entry_chain: ChainId, entry_network: Network, chain: ChainId, network: Network) -> bool {
    entry_chain == chain && entry_network == network
}

fn positive(amount: &str) -> bool {
    !amount.is_empty() && amount.bytes().all(|b| b.is_ascii_digit()) && amount.bytes().any(|b| b != b'0')
}

#[uniffi::export]
pub fn save_from_payment(evidence: PaymentEvidence) -> SaveDecision {
    let refuse = |reason| SaveDecision::Refused { reason };
    let e = evidence;
    if e.direction != PaymentDirection::Out {
        return refuse(SaveRefusal::Received);
    }
    match e.status {
        PaymentStatus::Confirmed | PaymentStatus::Final => {}
        PaymentStatus::Signed | PaymentStatus::Pending | PaymentStatus::Unseen => {
            return refuse(SaveRefusal::NotConfirmed);
        }
        PaymentStatus::Failed | PaymentStatus::Rejected => return refuse(SaveRefusal::Failed),
        PaymentStatus::Superseded | PaymentStatus::Replaced => return refuse(SaveRefusal::Replaced),
        PaymentStatus::Reorged => return refuse(SaveRefusal::Reorged),
    }
    match e.signer {
        PaymentSigner::SignedHere | PaymentSigner::Wallet => {}
        PaymentSigner::Other => return refuse(SaveRefusal::NotAuthorized),
        PaymentSigner::Unknown => return refuse(SaveRefusal::SignerUnknown),
    }
    match e.kind {
        PaymentKind::Transfer => {}
        PaymentKind::Internal => return refuse(SaveRefusal::Internal),
        PaymentKind::Data => return refuse(SaveRefusal::DataOnly),
        PaymentKind::Placeholder => return refuse(SaveRefusal::Placeholder),
    }
    if !positive(&e.amount) {
        return refuse(SaveRefusal::NotPositive);
    }
    if !e.owner_resolved {
        return refuse(SaveRefusal::OwnerUnresolved);
    }
    let own: Vec<String> = e
        .own_addresses
        .iter()
        .filter_map(|a| match book_check_address(e.chain, e.network, a.clone()) {
            BookAddress::Valid { identity, .. } => Some(identity),
            _ => None,
        })
        .collect();
    let mut external: Vec<(String, String)> = Vec::new();
    for d in &e.destinations {
        match book_check_address(e.chain, e.network, d.clone()) {
            BookAddress::Valid { display, identity } => {
                if !own.contains(&identity) && !external.iter().any(|(_, i)| *i == identity) {
                    external.push((display, identity));
                }
            }
            _ => return refuse(SaveRefusal::InvalidDestination),
        }
    }
    let mut it = external.into_iter();
    match (it.next(), it.next()) {
        (None, _) => refuse(SaveRefusal::SelfTransfer),
        (Some((display, identity)), None) => SaveDecision::Allowed { display, identity },
        (Some(_), Some(_)) => refuse(SaveRefusal::SeveralRecipients),
    }
}

#[uniffi::export]
pub fn book_payment_still_proves(saved_identity: String, evidence: Option<PaymentEvidence>) -> bool {
    match evidence.map(save_from_payment) {
        Some(SaveDecision::Allowed { identity, .. }) => identity == saved_identity,
        _ => false,
    }
}
