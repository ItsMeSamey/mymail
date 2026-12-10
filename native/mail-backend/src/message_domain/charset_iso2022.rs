//! ISO-2022-JP carrier variants, following Mail's legacy conversion to Shift_JIS.

use alloc::vec::Vec;

enum Charset {
    Ascii,
    JisX0201,
    JisX0208,
}

/// Translate the byte stream before applying the platform Shift_JIS decoder.
/// `None` corresponds to the legacy stream's `MalformedInputException`.
pub(super) fn to_shift_jis(bytes: &[u8]) -> Option<Vec<u8>> {
    let mut input = bytes.iter().copied();
    let mut output = Vec::with_capacity(bytes.len());
    let mut charset = Charset::Ascii;
    while let Some(first) = input.next() {
        match first {
            0x1b => {
                charset = match input.next()? {
                    b'(' => match input.next()? {
                        b'B' | b'J' => Charset::Ascii,
                        // CP50221 extension, retained by the legacy stream.
                        b'I' => Charset::JisX0201,
                        _ => return None,
                    },
                    b'$' => match input.next()? {
                        b'@' | b'B' => Charset::JisX0208,
                        _ => return None,
                    },
                    _ => return None,
                };
            }
            b'\r' | b'\n' => {
                charset = Charset::Ascii;
                output.push(first);
            }
            0x21..=0x7e => match charset {
                Charset::Ascii => output.push(first),
                Charset::JisX0201 => output.push(first + 0x80),
                Charset::JisX0208 => {
                    let second = input.next()?;
                    if !(0x21..=0x7e).contains(&second) {
                        return None;
                    }
                    let lead = (first + 1) / 2 + if first < 0x5f { 0x70 } else { 0xb0 };
                    let trail = second
                        + if first % 2 == 0 {
                            0x7e
                        } else if second < 0x60 {
                            0x1f
                        } else {
                            0x20
                        };
                    output.extend_from_slice(&[lead, trail]);
                }
            },
            // Controls, DEL, and high bytes pass through at a character boundary.
            _ => output.push(first),
        }
    }
    Some(output)
}
