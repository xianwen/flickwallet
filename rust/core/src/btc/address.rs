use super::encoding::{hash160, segwit_decode, segwit_encode};
use crate::chain::{AddressCheck, Network};
use crate::codec::base58check_decode;
use crate::error::{Result, encoding};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Address {
    P2pkh([u8; 20]),
    P2sh([u8; 20]),
    P2wpkh([u8; 20]),
    P2wsh([u8; 32]),
    P2tr([u8; 32]),
}

pub fn hrp(network: Network) -> &'static str {
    match network {
        Network::Mainnet => "bc",
        Network::Testnet => "tb",
    }
}

fn base58_versions(network: Network) -> (u8, u8) {
    match network {
        Network::Mainnet => (0x00, 0x05),
        Network::Testnet => (0x6f, 0xc4),
    }
}

pub fn p2wpkh(network: Network, pubkey: &[u8; 33]) -> String {
    segwit_encode(hrp(network), 0, &hash160(pubkey))
}

impl Address {
    pub fn parse(network: Network, input: &str) -> Result<Address> {
        let s = input.trim();
        let lower = s.to_ascii_lowercase();
        if lower.starts_with(&format!("{}1", hrp(network))) {
            let (version, program) = segwit_decode(hrp(network), s)?;
            let program = program.as_slice();
            let unsupported = || encoding("unsupported witness version");
            return match version {
                0 => match program.try_into() {
                    Ok(h) => Ok(Address::P2wpkh(h)),
                    Err(_) => program.try_into().map(Address::P2wsh).map_err(|_| unsupported()),
                },
                1 => program.try_into().map(Address::P2tr).map_err(|_| unsupported()),
                _ => Err(unsupported()),
            };
        }
        let p = base58check_decode(s)?;
        let [version, h @ ..]: [u8; 21] = p.as_slice().try_into().map_err(|_| encoding("bad address length"))?;
        let (pkh, sh) = base58_versions(network);
        match version {
            v if v == pkh => Ok(Address::P2pkh(h)),
            v if v == sh => Ok(Address::P2sh(h)),
            _ => Err(encoding("address is for another network")),
        }
    }

    pub fn script_pubkey(&self) -> Vec<u8> {
        match self {
            Address::P2pkh(h) => [&[0x76, 0xa9, 0x14][..], h, &[0x88, 0xac]].concat(),
            Address::P2sh(h) => [&[0xa9, 0x14][..], h, &[0x87]].concat(),
            Address::P2wpkh(h) => [&[0x00, 0x14][..], h].concat(),
            Address::P2wsh(h) => [&[0x00, 0x20][..], h].concat(),
            Address::P2tr(h) => [&[0x51, 0x20][..], h].concat(),
        }
    }

    pub fn display(&self, network: Network) -> String {
        let (pkh, sh) = base58_versions(network);
        match self {
            Address::P2pkh(h) => crate::codec::base58check_encode(&[&[pkh][..], h].concat()),
            Address::P2sh(h) => crate::codec::base58check_encode(&[&[sh][..], h].concat()),
            Address::P2wpkh(h) => segwit_encode(hrp(network), 0, h),
            Address::P2wsh(h) => segwit_encode(hrp(network), 0, h),
            Address::P2tr(h) => segwit_encode(hrp(network), 1, h),
        }
    }

    pub fn dust_limit(&self) -> u64 {
        match self {
            Address::P2pkh(_) => 546,
            Address::P2sh(_) => 540,
            Address::P2wpkh(_) => 294,
            Address::P2wsh(_) | Address::P2tr(_) => 330,
        }
    }

    #[expect(clippy::arithmetic_side_effects, reason = "a script_pubkey is at most 34 bytes")]
    pub fn output_vbytes(&self) -> u64 {
        9 + self.script_pubkey().len() as u64
    }
}

pub fn invalid_reason(network: Network, input: &str) -> &'static str {
    let s = input.trim().to_ascii_lowercase();
    if s.starts_with("0x") {
        "ethereum address"
    } else if s.starts_with("lnbc") || s.starts_with("lntb") {
        "lightning invoice"
    } else if network == Network::Mainnet && s.starts_with("tb1") {
        "testnet address"
    } else if s.starts_with("bitcoin:") {
        "payment link"
    } else {
        "not a bitcoin address"
    }
}

pub fn validate(network: Network, input: &str) -> AddressCheck {
    match Address::parse(network, input) {
        Ok(a) => AddressCheck::Valid { normalized: a.display(network) },
        Err(_) => AddressCheck::Invalid { reason: invalid_reason(network, input).to_owned() },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_every_standard_type() {
        let cases = [
            ("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa", "76a91462e907b15cbf27d5425399ebf6f0fb50ebb88f1888ac"),
            ("3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy", "a914b472a266d0bd89c13706a4132ccfb16f7c3b9fcb87"),
            ("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", "0014751e76e8199196d454941c45d1b3a323f1433bd6"),
            (
                "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0",
                "512079be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
            ),
        ];
        for (a, spk) in cases {
            let parsed = Address::parse(Network::Mainnet, a).unwrap();
            assert_eq!(hex::encode(parsed.script_pubkey()), spk, "{a}");
            assert_eq!(parsed.display(Network::Mainnet), a);
        }
        assert_eq!(
            validate(Network::Mainnet, "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4"),
            AddressCheck::Valid { normalized: "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4".to_owned() }
        );
    }

    #[test]
    fn refuses_wrong_network_and_other_things() {
        let reason = |s: &str| match validate(Network::Mainnet, s) {
            AddressCheck::Invalid { reason } => reason,
            other => panic!("{s} should be invalid, got {other:?}"),
        };
        assert_eq!(reason("0x9858EfFD232B4033E47d90003D41EC34EcaEda94"), "ethereum address");
        assert_eq!(reason("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"), "testnet address");
        assert_eq!(reason("lnbc1500n1pslw7"), "lightning invoice");
        assert_eq!(reason("bitcoin:bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"), "payment link");
        assert_eq!(reason("hello"), "not a bitcoin address");
        assert_eq!(reason("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t5"), "not a bitcoin address");
        assert!(matches!(
            validate(Network::Testnet, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"),
            AddressCheck::Invalid { .. }
        ));
        assert!(Address::parse(Network::Mainnet, "bc1zw508d6qejxtdg4y5r3zarvaryvaxxpcs").is_err());
    }

    #[test]
    fn bip84_receive_and_change_addresses() {
        let pk = |h: &str| -> [u8; 33] { hex::decode(h).unwrap().try_into().unwrap() };
        assert_eq!(
            p2wpkh(Network::Mainnet, &pk("0330d54fd0dd420a6e5f8d3624f5f3482cae350f79d5f0753bf5beef9c2d91af3c")),
            "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
        );
        assert_eq!(
            p2wpkh(Network::Mainnet, &pk("03e775fd51f0dfb8cd865d9ff1cca2a158cf651fe997fdc9fee9c1d3b5e995ea77")),
            "bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g"
        );
        assert_eq!(
            p2wpkh(Network::Mainnet, &pk("03025324888e429ab8e3dbaf1f7802648b9cd01e9b418485c5fa4c1b9b5700e1a6")),
            "bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el"
        );
    }
}
