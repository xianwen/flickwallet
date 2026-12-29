use super::address;
use super::u256::{self, U256};
use crate::error::{Result, encoding};

pub const TRANSFER_SELECTOR: [u8; 4] = [0xa9, 0x05, 0x9c, 0xbb];
pub const BALANCE_OF_SELECTOR: [u8; 4] = [0x70, 0xa0, 0x82, 0x31];
pub const TRANSFER_TOPIC: [u8; 32] = [
    0xdd, 0xf2, 0x52, 0xad, 0x1b, 0xe2, 0xc8, 0x9b, 0x69, 0xc2, 0xb0, 0x68, 0xfc, 0x37, 0x8d, 0xaa, 0x95, 0x2b, 0xa7,
    0xf1, 0x63, 0xc4, 0xa1, 0x16, 0x28, 0xf5, 0x5a, 0x4d, 0xf5, 0x23, 0xb3, 0xef,
];

fn address_word(addr: &[u8; 20]) -> [u8; 32] {
    let mut w = [0u8; 32];
    w[12..].copy_from_slice(addr);
    w
}

fn word_to_address(word: &[u8]) -> Result<[u8; 20]> {
    let bad = || encoding("not an ABI-encoded address");
    let word: &[u8; 32] = word.try_into().map_err(|_| bad())?;
    let (pad, addr) = word.split_first_chunk::<12>().ok_or_else(bad)?;
    if pad.iter().any(|&b| b != 0) {
        return Err(bad());
    }
    addr.try_into().map_err(|_| bad())
}

pub fn erc20_transfer(to: &[u8; 20], amount: &U256) -> Vec<u8> {
    let mut out = Vec::with_capacity(68);
    out.extend_from_slice(&TRANSFER_SELECTOR);
    out.extend_from_slice(&address_word(to));
    out.extend_from_slice(amount);
    out
}

pub fn erc20_balance_of(owner: &[u8; 20]) -> Vec<u8> {
    let mut out = Vec::with_capacity(36);
    out.extend_from_slice(&BALANCE_OF_SELECTOR);
    out.extend_from_slice(&address_word(owner));
    out
}

pub fn decode_uint256(data: &[u8]) -> Result<String> {
    let word: &U256 = data.try_into().map_err(|_| encoding("expected exactly 32 bytes"))?;
    Ok(u256::to_decimal(word))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferLog {
    pub from: String,
    pub to: String,
    pub amount: String,
}

pub fn decode_transfer_log(topics: &[Vec<u8>], data: &[u8]) -> Result<TransferLog> {
    let [topic0, from, to] = topics else {
        return Err(encoding("an ERC-20 Transfer log has 3 topics"));
    };
    if topic0.as_slice() != TRANSFER_TOPIC {
        return Err(encoding("topic0 is not Transfer(address,address,uint256)"));
    }
    let from = word_to_address(from)?;
    let to = word_to_address(to)?;
    Ok(TransferLog { from: address::to_checksum(&from), to: address::to_checksum(&to), amount: decode_uint256(data)? })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::keccak::keccak256;

    #[test]
    fn selectors_match_keccak() {
        assert_eq!(keccak256(b"transfer(address,uint256)")[..4], TRANSFER_SELECTOR);
        assert_eq!(keccak256(b"balanceOf(address)")[..4], BALANCE_OF_SELECTOR);
        assert_eq!(keccak256(b"Transfer(address,address,uint256)"), TRANSFER_TOPIC);
    }

    #[test]
    fn decode_uint256_rejects_wrong_length() {
        assert!(decode_uint256(&[]).is_err());
        assert!(decode_uint256(&[0u8; 31]).is_err());
        assert!(decode_uint256(&[0u8; 64]).is_err());
        assert_eq!(decode_uint256(&[0u8; 32]).unwrap(), "0");
    }

    #[test]
    fn transfer_log_shape_checks() {
        let from = address_word(&[0x11; 20]).to_vec();
        let to = address_word(&[0x22; 20]).to_vec();
        let amount = u256::from_u64(5).to_vec();
        let ok = decode_transfer_log(&[TRANSFER_TOPIC.to_vec(), from.clone(), to.clone()], &amount).unwrap();
        assert_eq!(ok.amount, "5");
        assert!(
            decode_transfer_log(&[TRANSFER_TOPIC.to_vec(), from.clone(), to.clone(), amount.clone()], &[]).is_err()
        );
        let approval = keccak256(b"Approval(address,address,uint256)").to_vec();
        assert!(decode_transfer_log(&[approval, from.clone(), to.clone()], &amount).is_err());
        let mut dirty = from.clone();
        dirty[0] = 1;
        assert!(decode_transfer_log(&[TRANSFER_TOPIC.to_vec(), dirty, to], &amount).is_err());
    }
}
