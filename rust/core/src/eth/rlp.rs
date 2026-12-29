use crate::codec::trim_leading_zeros;

#[expect(
    clippy::arithmetic_side_effects,
    reason = "short form: len <= 55, so base + len <= 0xf7; long form: at most 8 length bytes"
)]
pub(crate) fn length_prefix(len: usize, short_base: u8, long_base: u8, out: &mut Vec<u8>) {
    if len <= 55 {
        out.push(short_base + len as u8);
    } else {
        let be = (len as u64).to_be_bytes();
        let len_bytes = trim_leading_zeros(&be);
        out.push(long_base + len_bytes.len() as u8);
        out.extend_from_slice(len_bytes);
    }
}

pub fn bytes(data: &[u8], out: &mut Vec<u8>) {
    match data {
        [b] if *b < 0x80 => out.push(*b),
        _ => {
            length_prefix(data.len(), 0x80, 0xb7, out);
            out.extend_from_slice(data);
        }
    }
}

pub fn uint(be: &[u8], out: &mut Vec<u8>) {
    bytes(trim_leading_zeros(be), out);
}

pub fn u64(v: u64, out: &mut Vec<u8>) {
    uint(&v.to_be_bytes(), out);
}

pub fn list(payload: &[u8], out: &mut Vec<u8>) {
    length_prefix(payload.len(), 0xc0, 0xf7, out);
    out.extend_from_slice(payload);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn enc_bytes(d: &[u8]) -> String {
        let mut o = Vec::new();
        bytes(d, &mut o);
        hex::encode(o)
    }

    #[test]
    fn spec_examples() {
        assert_eq!(enc_bytes(b"dog"), "83646f67");
        assert_eq!(enc_bytes(b""), "80");
        assert_eq!(enc_bytes(&[0x00]), "00");
        assert_eq!(enc_bytes(&[0x0f]), "0f");
        assert_eq!(enc_bytes(&[0x04, 0x00]), "820400");
        let mut o = Vec::new();
        u64(0, &mut o);
        u64(15, &mut o);
        u64(1024, &mut o);
        assert_eq!(hex::encode(&o), "800f820400");
        let mut payload = Vec::new();
        bytes(b"cat", &mut payload);
        bytes(b"dog", &mut payload);
        let mut l = Vec::new();
        list(&payload, &mut l);
        assert_eq!(hex::encode(l), "c88363617483646f67");
        let mut empty = Vec::new();
        list(&[], &mut empty);
        assert_eq!(hex::encode(empty), "c0");
        let lorem = b"Lorem ipsum dolor sit amet, consectetur adipisicing elit";
        assert_eq!(&enc_bytes(lorem)[..4], "b838");
    }
}
