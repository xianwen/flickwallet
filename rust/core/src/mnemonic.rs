use bip39::Language;
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::error::{CoreError, Result};

pub struct Seed(pub(crate) Zeroizing<[u8; 64]>);

impl Seed {
    pub fn as_bytes(&self) -> &[u8; 64] {
        &self.0
    }
}

pub fn entropy_len_for_words(word_count: u32) -> Result<usize> {
    match word_count {
        12 => Ok(16),
        24 => Ok(32),
        count => Err(CoreError::WrongWordCount { count }),
    }
}

fn check_product_entropy(entropy: &[u8]) -> Result<()> {
    match entropy.len() {
        16 | 32 => Ok(()),
        len => Err(CoreError::InvalidEntropy { len: len as u32 }),
    }
}

pub fn generate_entropy(word_count: u32) -> Result<Zeroizing<Vec<u8>>> {
    let len = entropy_len_for_words(word_count)?;
    let mut entropy = Zeroizing::new(vec![0u8; len]);
    getrandom::fill(&mut entropy).map_err(|_| CoreError::Random)?;
    Ok(entropy)
}

#[expect(clippy::arithmetic_side_effects, reason = "entropy is 16 to 32 bytes (checked), so bit counts stay below 300")]
#[expect(
    clippy::indexing_slicing,
    reason = "bit i < total_bits: below 8 * len it is in `entropy`, else (i - 8 * len) / 8 = 0 indexes `hash`"
)]
pub fn entropy_to_indices_any(entropy: &[u8]) -> Result<Zeroizing<Vec<u16>>> {
    if !(16..=32).contains(&entropy.len()) || !entropy.len().is_multiple_of(4) {
        return Err(CoreError::InvalidEntropy { len: entropy.len() as u32 });
    }
    let checksum_bits = entropy.len() / 4;
    let hash = Zeroizing::new(<[u8; 32]>::from(Sha256::digest(entropy)));
    let total_bits = entropy.len() * 8 + checksum_bits;
    let bit = |i: usize| -> u16 {
        let byte = if i < entropy.len() * 8 { entropy[i / 8] } else { hash[(i - entropy.len() * 8) / 8] };
        ((byte >> (7 - (i % 8))) & 1) as u16
    };
    let mut indices = Zeroizing::new(Vec::with_capacity(total_bits / 11));
    indices.extend((0..total_bits / 11).map(|w| (0..11).fold(0u16, |acc, b| (acc << 1) | bit(w * 11 + b))));
    Ok(indices)
}

#[expect(clippy::arithmetic_side_effects, reason = "count is 12 to 24 (checked), so bit counts stay below 300")]
#[expect(
    clippy::indexing_slicing,
    reason = "count is 12 to 24 and a multiple of 3: i / 11 < count, entropy_bits is a multiple of 8, checksum_bits <= 8"
)]
pub fn indices_to_entropy_any(indices: &[u16]) -> Result<Zeroizing<Vec<u8>>> {
    let count = indices.len();
    if !(12..=24).contains(&count) || !count.is_multiple_of(3) {
        return Err(CoreError::WrongWordCount { count: count as u32 });
    }
    if let Some(position) = indices.iter().position(|&i| i >= 2048) {
        return Err(CoreError::InvalidPhrase { position: position as u32 });
    }
    let total_bits = count * 11;
    let checksum_bits = count / 3;
    let entropy_bits = total_bits - checksum_bits;
    let bit = |i: usize| -> u8 { ((indices[i / 11] >> (10 - (i % 11))) & 1) as u8 };
    let mut entropy = Zeroizing::new(vec![0u8; entropy_bits / 8]);
    for i in 0..entropy_bits {
        entropy[i / 8] |= bit(i) << (7 - (i % 8));
    }
    let hash = Zeroizing::new(<[u8; 32]>::from(Sha256::digest(&entropy[..])));
    let mut diff = 0u8;
    for i in 0..checksum_bits {
        let expected = (hash[i / 8] >> (7 - (i % 8))) & 1;
        diff |= expected ^ bit(entropy_bits + i);
    }
    if diff != 0 {
        return Err(CoreError::BadChecksum);
    }
    Ok(entropy)
}

pub fn entropy_to_indices(entropy: &[u8]) -> Result<Zeroizing<Vec<u16>>> {
    check_product_entropy(entropy)?;
    entropy_to_indices_any(entropy)
}

pub fn indices_to_entropy(indices: &[u16]) -> Result<Zeroizing<Vec<u8>>> {
    entropy_len_for_words(indices.len() as u32)?;
    indices_to_entropy_any(indices)
}

pub fn phrase_to_entropy(phrase: &str) -> Result<Zeroizing<Vec<u8>>> {
    let count = phrase.split_whitespace().count() as u32;
    entropy_len_for_words(count)?;
    let mut indices = Zeroizing::new(Vec::with_capacity(count as usize));
    for (position, word) in phrase.split_whitespace().enumerate() {
        let lower = Zeroizing::new(word.to_lowercase());
        match Language::English.find_word(&lower) {
            Some(index) => indices.push(index),
            None => return Err(CoreError::InvalidPhrase { position: position as u32 }),
        }
    }
    indices_to_entropy(&indices)
}

pub fn wordlist() -> &'static [&'static str; 2048] {
    Language::English.word_list()
}

#[expect(clippy::arithmetic_side_effects, reason = "at most 24 words of at most 8 letters; 8 + a passphrase length")]
pub fn seed_from_entropy(entropy: &[u8], passphrase: &str) -> Result<Seed> {
    if !passphrase.is_ascii() {
        return Err(crate::error::encoding("passphrase must be ASCII"));
    }
    let indices = entropy_to_indices_any(entropy)?;
    let words = wordlist();
    let word = |i: u16| words.get(usize::from(i)).copied().ok_or(CoreError::Internal);
    let len =
        indices.iter().try_fold(0usize, |len, &i| Ok::<_, CoreError>(len + word(i)?.len() + 1))?.saturating_sub(1);
    let mut phrase = Zeroizing::new(String::with_capacity(len));
    for (n, &i) in indices.iter().enumerate() {
        if n > 0 {
            phrase.push(' ');
        }
        phrase.push_str(word(i)?);
    }
    let mut salt = Zeroizing::new(String::with_capacity(8 + passphrase.len()));
    salt.push_str("mnemonic");
    salt.push_str(passphrase);
    let mut seed = Zeroizing::new([0u8; 64]);
    pbkdf2::pbkdf2_hmac::<sha2::Sha512>(phrase.as_bytes(), salt.as_bytes(), 2048, &mut seed[..]);
    Ok(Seed(seed))
}

#[cfg(test)]
mod tests {
    use super::*;

    const ABANDON_ABOUT: &str =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    #[test]
    fn generate_lengths_and_round_trip() {
        for (words, len) in [(12, 16), (24, 32)] {
            let e = generate_entropy(words).unwrap();
            assert_eq!(e.len(), len);
            let idx = entropy_to_indices(&e).unwrap();
            assert_eq!(idx.len(), words as usize);
            assert_eq!(*indices_to_entropy(&idx).unwrap(), *e);
        }
        assert_ne!(*generate_entropy(12).unwrap(), *generate_entropy(12).unwrap());
    }

    #[test]
    fn generate_rejects_other_counts() {
        for n in [0, 11, 15, 18, 21, 25] {
            assert_eq!(generate_entropy(n).unwrap_err(), CoreError::WrongWordCount { count: n });
        }
    }

    #[test]
    fn phrase_parsing_is_lenient_about_spacing_and_case() {
        let messy = format!("  {}\n", ABANDON_ABOUT.replace(' ', "  \t").to_uppercase());
        assert_eq!(*phrase_to_entropy(&messy).unwrap(), vec![0u8; 16]);
    }

    #[test]
    fn phrase_errors() {
        assert_eq!(phrase_to_entropy("abandon abandon").unwrap_err(), CoreError::WrongWordCount { count: 2 });
        let fifteen = ["abandon"; 14].join(" ") + " address";
        assert_eq!(phrase_to_entropy(&fifteen).unwrap_err(), CoreError::WrongWordCount { count: 15 });
        let bad_word = ABANDON_ABOUT.replacen("abandon", "abandonx", 1);
        assert_eq!(phrase_to_entropy(&bad_word).unwrap_err(), CoreError::InvalidPhrase { position: 0 });
        let third = ABANDON_ABOUT.replacen("abandon abandon abandon", "abandon abandon zzz", 1);
        assert_eq!(phrase_to_entropy(&third).unwrap_err(), CoreError::InvalidPhrase { position: 2 });
        let bad_checksum = ABANDON_ABOUT.replace("about", "abandon");
        assert_eq!(phrase_to_entropy(&bad_checksum).unwrap_err(), CoreError::BadChecksum);
    }

    #[test]
    fn index_errors() {
        let mut idx = vec![0u16; 12];
        idx[5] = 2048;
        assert_eq!(indices_to_entropy(&idx).unwrap_err(), CoreError::InvalidPhrase { position: 5 });
        assert_eq!(indices_to_entropy(&[0u16; 18]).unwrap_err(), CoreError::WrongWordCount { count: 18 });
        assert_eq!(entropy_to_indices(&[0u8; 20]).unwrap_err(), CoreError::InvalidEntropy { len: 20 });
    }

    #[test]
    fn wordlist_is_english() {
        let w = wordlist();
        assert_eq!((w[0], w[3], w[2047]), ("abandon", "about", "zoo"));
    }
}
