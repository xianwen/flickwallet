pub const MAX_NAME: u32 = 24;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum WalletNameCheck {
    Blank,
    Ok { name: String },
    TooLong { count: u32 },
    Taken { name: String },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum AccountNameChoice {
    Typed { name: String },
    Generated,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WalletNamingPreview {
    pub check: WalletNameCheck,
    pub first: AccountNameChoice,
    pub second: AccountNameChoice,
}

#[uniffi::export]
pub fn check_wallet_name(input: String, taken: Vec<String>) -> WalletNameCheck {
    let name = trim(&input);
    if name.is_empty() {
        return WalletNameCheck::Blank;
    }
    let count = utf16_len(name);
    if count > MAX_NAME {
        return WalletNameCheck::TooLong { count };
    }
    if let Some(other) = taken.iter().map(|t| trim(t)).find(|t| same_name(t, name)) {
        return WalletNameCheck::Taken { name: other.to_owned() };
    }
    WalletNameCheck::Ok { name: name.to_owned() }
}

#[uniffi::export]
pub fn suggest_account_name(wallet_name: Option<String>, index: u32, taken: Vec<String>) -> AccountNameChoice {
    let Some(base) = wallet_name.as_deref().map(trim).filter(|b| !b.is_empty() && !is_legacy_generated(b)) else {
        return AccountNameChoice::Generated;
    };
    let taken: Vec<&str> = taken.iter().map(|t| trim(t)).collect();
    let mut k = u64::from(index).saturating_add(1);
    loop {
        let name = format!("{base} {k}");
        if utf16_len(&name) > MAX_NAME {
            return AccountNameChoice::Generated;
        }
        if !taken.iter().any(|t| same_name(t, &name)) {
            return AccountNameChoice::Typed { name };
        }
        k = match k.checked_add(1) {
            Some(next) => next,
            None => return AccountNameChoice::Generated,
        };
    }
}

#[uniffi::export]
pub fn wallet_naming_preview(input: String, taken: Vec<String>) -> WalletNamingPreview {
    let check = check_wallet_name(input, taken);
    let base = match &check {
        WalletNameCheck::Ok { name } => Some(name.clone()),
        _ => None,
    };
    WalletNamingPreview {
        first: suggest_account_name(base.clone(), 0, Vec::new()),
        second: suggest_account_name(base, 1, Vec::new()),
        check,
    }
}

fn is_kotlin_space(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&c)
}

fn trim(s: &str) -> &str {
    s.trim_matches(is_kotlin_space)
}

fn utf16_len(s: &str) -> u32 {
    u32::try_from(s.encode_utf16().count()).unwrap_or(u32::MAX)
}

fn upper(c: char) -> char {
    if u32::from(c) > 0xFFFF {
        return c;
    }
    let mut it = c.to_uppercase();
    match (it.next(), it.next()) {
        (Some(u), None) if u32::from(u) <= 0xFFFF => u,
        _ => c,
    }
}

fn lower(c: char) -> char {
    if u32::from(c) > 0xFFFF {
        return c;
    }
    match c.to_lowercase().next() {
        Some(l) if u32::from(l) <= 0xFFFF => l,
        _ => c,
    }
}

fn same_name(a: &str, b: &str) -> bool {
    let (mut x, mut y) = (a.chars(), b.chars());
    loop {
        match (x.next(), y.next()) {
            (None, None) => return true,
            (Some(p), Some(q)) => {
                if p != q && upper(p) != upper(q) && lower(upper(p)) != lower(upper(q)) {
                    return false;
                }
            }
            _ => return false,
        }
    }
}

fn is_legacy_generated(name: &str) -> bool {
    let mut parts = name.splitn(2, ' ');
    let (Some(word), Some(number)) = (parts.next(), parts.next()) else {
        return false;
    };
    same_name(word, "Wallet")
        && !number.is_empty()
        && number.bytes().all(|b| b.is_ascii_digit())
        && number.bytes().any(|b| b != b'0')
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kotlin_trim_keeps_nel_and_drops_unit_separators() {
        assert_eq!(trim("\u{85}a\u{85}"), "\u{85}a\u{85}");
        assert_eq!(trim("\u{1f}a\u{a0}"), "a");
    }

    #[test]
    fn dotted_capital_i_folds_like_java() {
        assert!(same_name("\u{130}", "i"));
        assert!(!same_name("ß", "SS"));
    }

    #[test]
    fn legacy_generated_pattern() {
        assert!(is_legacy_generated("wallet 3"));
        assert!(!is_legacy_generated("Wallet 0"));
        assert!(!is_legacy_generated("Wallet 3a"));
        assert!(!is_legacy_generated("Wallets 3"));
    }
}
