//! ISO-2022-JP carrier variants, following Mail's legacy conversion to Shift_JIS.

#[derive(Default, Debug, Clone, Copy)]
pub struct Block {
    pub mode: u8,
    pub read: usize,
    pub written: usize,
    pub malformed: bool,
}

/// Convert complete characters in-place. Output never overtakes input; any
/// incomplete escape (at most two bytes) or pair is left intact for refill.
/// A malformed sequence is consumed but its successor remains unread.
pub fn convert(bytes: &mut [u8], mode: u8) -> Block {
    const ASCII: u8 = 0;
    const KANA: u8 = 1;
    const DOUBLE: u8 = 2;
    let mut block = Block { mode, ..Block::default() };
    while block.read < bytes.len() {
        let i = block.read;
        let first = bytes[i];
        match first {
            0x1b => {
                let Some(&selector) = bytes.get(i + 1) else { break };
                if !matches!(selector, b'(' | b'$') {
                    block.read += 2;
                    block.malformed = true;
                    break;
                }
                let Some(&code) = bytes.get(i + 2) else { break };
                block.read += 3;
                block.mode = match (selector, code) {
                    (b'(', b'B' | b'J') => ASCII,
                    (b'(', b'I') => KANA, // CP50221 extension
                    (b'$', b'@' | b'B') => DOUBLE,
                    _ => { block.malformed = true; break; }
                };
                continue;
            }
            b'\r' | b'\n' => block.mode = ASCII,
            0x21..=0x7e if block.mode == DOUBLE => {
                let Some(&second) = bytes.get(i + 1) else { break };
                block.read += 2;
                if !(0x21..=0x7e).contains(&second) {
                    block.malformed = true;
                    break;
                }
                bytes[block.written] = (first + 1) / 2 + if first < 0x5f { 0x70 } else { 0xb0 };
                bytes[block.written + 1] = second + if first % 2 == 0 { 0x7e }
                    else if second < 0x60 { 0x1f } else { 0x20 };
                block.written += 2;
                continue;
            }
            _ => {}
        }
        bytes[block.written] = if block.mode == KANA && first.is_ascii_graphic() {
            first + 0x80
        } else { first };
        block.read += 1;
        block.written += 1;
    }
    block
}

#[cfg(feature = "charset")]
pub(crate) fn to_shift_jis(bytes: &[u8]) -> Option<alloc::vec::Vec<u8>> {
    let mut output = bytes.to_vec();
    let block = convert(&mut output, 0);
    if block.malformed || block.read != bytes.len() { return None; }
    output.truncate(block.written);
    Some(output)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_preserve_escapes_pairs_and_line_reset() {
        let source = b"A\x1b$B\x24\x22\x1b(I!\rZ\x1b(J!";
        for split in 0..=source.len() {
            let mut buf = *source;
            let first = convert(&mut buf[..split], 0);
            assert!(!first.malformed && split - first.read <= 2);
            let rest = convert(&mut buf[first.read..], first.mode);
            assert!(!rest.malformed && first.read + rest.read == source.len());
            buf.copy_within(first.read..first.read + rest.written, first.written);
            assert_eq!(&buf[..first.written + rest.written], b"A\x82\xa0\xa1\rZ!");
        }
    }

    #[test]
    fn bad_selector_stops_after_error_and_preserves_suffix() {
        let mut buf = *b"x\x1b!y";
        let block = convert(&mut buf, 0);
        assert!(block.malformed);
        assert_eq!((block.read, block.written), (3, 1));
        assert_eq!(&buf[block.read..], b"y");
    }
}
