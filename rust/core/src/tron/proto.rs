pub fn put_varint(out: &mut Vec<u8>, mut v: u64) {
    while v >= 0x80 {
        out.push((v as u8) | 0x80);
        v >>= 7;
    }
    out.push(v as u8);
}

fn put_tag(out: &mut Vec<u8>, field: u32, wire: u8) {
    put_varint(out, ((field as u64) << 3) | wire as u64);
}

pub fn put_uint(out: &mut Vec<u8>, field: u32, v: u64) {
    if v != 0 {
        put_tag(out, field, 0);
        put_varint(out, v);
    }
}

pub fn put_bytes(out: &mut Vec<u8>, field: u32, v: &[u8]) {
    if !v.is_empty() {
        put_tag(out, field, 2);
        put_varint(out, v.len() as u64);
        out.extend_from_slice(v);
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Value<'a> {
    Varint(u64),
    Bytes(&'a [u8]),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Field<'a> {
    pub number: u64,
    pub value: Value<'a>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Malformed;

#[expect(clippy::arithmetic_side_effects, reason = "i < 10, so the shift is at most 63; i + 1 <= input.len()")]
fn read_varint(input: &[u8]) -> Result<(u64, &[u8]), Malformed> {
    let mut v: u64 = 0;
    for (i, &b) in input.iter().enumerate().take(10) {
        let bits = (b & 0x7f) as u64;
        if i == 9 && b > 1 {
            return Err(Malformed);
        }
        v |= bits << (7 * i);
        if b & 0x80 == 0 {
            if i > 0 && b == 0 {
                return Err(Malformed);
            }
            return input.get(i + 1..).map(|rest| (v, rest)).ok_or(Malformed);
        }
    }
    Err(Malformed)
}

pub fn read_fields(mut input: &[u8]) -> Result<Vec<Field<'_>>, Malformed> {
    let mut fields = Vec::new();
    while !input.is_empty() {
        let (tag, rest) = read_varint(input)?;
        let number = tag >> 3;
        if number == 0 || number > u32::MAX as u64 >> 3 {
            return Err(Malformed);
        }
        let (value, rest) = match tag & 7 {
            0 => {
                let (v, rest) = read_varint(rest)?;
                (Value::Varint(v), rest)
            }
            2 => {
                let (len, rest) = read_varint(rest)?;
                let len = usize::try_from(len).map_err(|_| Malformed)?;
                let (bytes, rest) = rest.split_at_checked(len).ok_or(Malformed)?;
                (Value::Bytes(bytes), rest)
            }
            _ => return Err(Malformed),
        };
        fields.push(Field { number, value });
        input = rest;
    }
    Ok(fields)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn varints_round_trip_and_reject_padding() {
        for v in [0u64, 1, 127, 128, 300, 1_765_459_260_000, i64::MAX as u64, u64::MAX] {
            let mut out = Vec::new();
            put_varint(&mut out, v);
            assert_eq!(read_varint(&out), Ok((v, &[][..])), "{v}");
        }
        assert_eq!(read_varint(&[0x80, 0x00]), Err(Malformed));
        assert_eq!(read_varint(&[0x81, 0x80, 0x00]), Err(Malformed));
        assert_eq!(read_varint(&[0x80]), Err(Malformed));
        assert_eq!(read_varint(&[0xff; 10]), Err(Malformed));
        assert_eq!(read_varint(&[0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x02]), Err(Malformed));
    }

    #[test]
    fn reader_refuses_bad_wire_types_and_lengths() {
        assert_eq!(read_fields(&[0x0d, 0, 0, 0, 0]), Err(Malformed));
        assert_eq!(read_fields(&[0x00, 0x01]), Err(Malformed));
        assert_eq!(read_fields(&[0x0a, 0x03, 1, 2]), Err(Malformed));
        assert_eq!(
            read_fields(&[0x08, 0x01, 0x12, 0x01, 0x07]),
            Ok(vec![Field { number: 1, value: Value::Varint(1) }, Field { number: 2, value: Value::Bytes(&[7]) }])
        );
    }
}
