//! RFC 2034 enhanced SMTP status code prefix (at most ten bytes).
use core::slice;

struct Prefix<'a>(&'a [u8]);

impl Prefix<'_> {
    fn next(&mut self) -> Result<u8, i32> {
        let (&byte, rest) = self.0.split_first().ok_or(-1)?;
        self.0 = rest;
        Ok(byte)
    }

    fn expect(&mut self, expected: u8) -> Result<(), i32> {
        let byte = self.next()?;
        if byte == expected {
            Ok(())
        } else {
            Err(unexpected(byte))
        }
    }

    fn number(&mut self) -> Result<i32, i32> {
        let first = self.next()?;
        if !first.is_ascii_digit() {
            return Err(unexpected(first));
        }
        let mut value = i32::from(first - b'0');
        for _ in 0..2 {
            if !self.0.first().is_some_and(u8::is_ascii_digit) {
                break;
            }
            value = value * 10 + i32::from(self.next()? - b'0');
        }
        Ok(value)
    }
}

fn unexpected(byte: u8) -> i32 {
    -3 - i32::from(byte)
}

fn parse(reply_class: i32, bytes: &[u8]) -> Result<i32, i32> {
    let mut prefix = Prefix(bytes);
    let class = prefix.next()?;
    if !matches!(class, b'2' | b'4' | b'5') {
        return Err(unexpected(class));
    }
    if i32::from(class - b'0') != reply_class {
        return Err(-2);
    }
    prefix.expect(b'.')?;
    let subject = prefix.number()?;
    prefix.expect(b'.')?;
    let detail = prefix.number()?;
    prefix.expect(b' ')?;
    let consumed = (bytes.len() - prefix.0.len()) as i32;
    Ok((consumed << 20) | (subject << 10) | detail)
}

/// High bits contain the consumed length, followed by two ten-bit numeric fields.
/// Negative results encode EOF (-1), class mismatch (-2), or an unexpected byte (-3-byte).
///
/// # Safety
/// The caller must supply count readable bytes at prefix for the duration of the call.
#[no_mangle]
pub unsafe extern "C" fn mail_smtp_status_v1(
    reply_class: i32,
    prefix: *const u8,
    count: usize,
) -> i32 {
    if prefix.is_null() || count > 10 {
        return -1;
    }
    let bytes = unsafe { slice::from_raw_parts(prefix, count) };
    parse(reply_class, bytes).unwrap_or_else(|error| error)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordinary_and_extended_codes() {
        assert_eq!(parse(2, b"2.1.0 OK"), Ok((6 << 20) | (1 << 10)));
        assert_eq!(parse(4, b"4.023.012 "), Ok((10 << 20) | (23 << 10) | 12));
        assert_eq!(parse(5, b"5.0.999 "), Ok((8 << 20) | 999));
    }

    #[test]
    fn preserves_tolerant_parser_diagnostics() {
        for prefix in [b"".as_slice(), b"2.", b"2.12", b"2.1.123"] {
            assert_eq!(parse(2, prefix), Err(-1));
        }
        assert_eq!(parse(2, b"5."), Err(-2));
        assert_eq!(parse(2, b"Request"), Err(unexpected(b'R')));
        assert_eq!(parse(2, b"2.1000.0 "), Err(unexpected(b'0')));
        assert_eq!(parse(2, b"2.0.1234 "), Err(unexpected(b'4')));
        assert_eq!(parse(2, b"2.0.0\xff"), Err(unexpected(0xff)));
    }
}
