//! Count the Android TextBody wire representation without allocating its full
//! Java UTF-8 byte array. The quoted state is the same state used for writes.
use super::quoted::{block, INPUT, OUTPUT};

const WINDOW: usize = 512;
const MAX_BYTES: usize = (WINDOW + 1) * 4;

fn high(unit: u16) -> bool { (0xd800..=0xdbff).contains(&unit) }

pub fn measure(units: usize, quote: bool, replacement: &[u8],
    mut read: impl FnMut(usize, &mut [u16]) -> Option<()>,
) -> Option<u64> {
    if replacement.len() > 4 { return None; }
    let mut input = [0u16; WINDOW + 1];
    let mut utf8 = [0u8; MAX_BYTES];
    let mut wire = [0u8; OUTPUT];
    let mut state = [0; 3];
    let mut pos = 0;
    let mut bytes = 0u64;
    let mut carry = None;
    while pos < units {
        let prefix = usize::from(carry.is_some());
        if let Some(unit) = carry.take() { input[0] = unit; }
        let count = (units - pos).min(WINDOW);
        read(pos, &mut input[prefix..prefix + count])?;
        pos += count;
        let mut used = prefix + count;
        if pos < units && high(input[used - 1]) {
            used -= 1;
            carry = Some(input[used]);
        }
        // Keep each valid pair whole; malformed units use the replacement
        // observed from the very JVM encoder used by TextBody.writeTo.
        let chars = char::decode_utf16(input[..used].iter().copied());
        if quote {
            let mut len = 0;
            for ch in chars {
                match ch {
                    Ok(ch) => len += ch.encode_utf8(&mut utf8[len..]).len(),
                    Err(_) => {
                        utf8[len..len + replacement.len()].copy_from_slice(replacement);
                        len += replacement.len();
                    }
                }
            }
            for chunk in utf8[..len].chunks(INPUT) {
                let n = block(&mut state, chunk, &mut wire, true, true, false)?;
                bytes = bytes.checked_add(n as u64)?;
            }
        } else {
            let n: usize = chars.map(|c| c.map_or(replacement.len(), char::len_utf8)).sum();
            bytes = bytes.checked_add(n as u64)?;
        }
    }
    if quote {
        let n = block(&mut state, &[], &mut wire, true, true, true)?;
        bytes = bytes.checked_add(n as u64)?;
    }
    Some(bytes)
}

#[test]
fn count_matches_legacy_utf8_and_qp_across_windows() {
    use alloc::vec::Vec;
    let vectors = [
        (alloc::vec![0xd800, 0xd801, 0xdc00, 0xdc00, 0xfeff], b"?\xf0\x90\x90\x80?\xef\xbb\xbf".to_vec()),
        ({
            let mut units = alloc::vec![b'a'.into(); WINDOW - 1];
            units.extend([0xd83d, 0xde00, 0xd800, 65, 0xdc00, 0x00e9, 13, 10]);
            units.extend("From . \r\n".encode_utf16());
            units
        }, {
            let mut bytes = alloc::vec![b'a'; WINDOW - 1];
            bytes.extend_from_slice(b"\xf0\x9f\x98\x80?A?\xc3\xa9\r\nFrom . \r\n");
            bytes
        }),
        ({
            let mut units = alloc::vec![0xd800; WINDOW];
            units.extend([0xd800, 9, 13]);
            units
        }, {
            let mut bytes = alloc::vec![b'?'; WINDOW + 1];
            bytes.extend_from_slice(b"\t\r");
            bytes
        }),
        (Vec::new(), Vec::new()),
    ];
    for (units, utf8) in vectors {
        let mut state = [0; 3];
        let mut out = [0u8; OUTPUT];
        let mut quoted = 0u64;
        for bytes in utf8.chunks(INPUT) {
            quoted += block(&mut state, bytes, &mut out, true, true, false).unwrap() as u64;
        }
        quoted += block(&mut state, &[], &mut out, true, true, true).unwrap() as u64;
        for (quote, expected) in [(true, quoted), (false, utf8.len() as u64)] {
            let count = measure(units.len(), quote, b"?", |at, out| {
                assert!(out.len() <= WINDOW);
                out.copy_from_slice(&units[at..at + out.len()]);
                Some(())
            });
            assert_eq!(count, Some(expected));
        }
    }
    let source = [0xd800, b'X'.into(), 0xdc00];
    for (quote, expected) in [(false, 7), (true, 19)] {
        assert_eq!(measure(source.len(), quote, b"\xef\xbf\xbd", |_, out| {
            out.copy_from_slice(&source);
            Some(())
        }), Some(expected));
    }
    assert_eq!(measure(WINDOW + 1, true, b"?", |_, _| None), None);
}
