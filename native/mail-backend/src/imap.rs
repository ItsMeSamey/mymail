use alloc::vec::Vec;

pub mod acknowledgement;
pub mod commands;
pub mod copy_uid;
pub mod fetch;
pub mod fields;
pub mod idle;
pub mod push;
pub mod replies;
pub mod search_page;
pub mod search_result;
pub mod session;
pub mod wire;

#[derive(Debug, PartialEq, Eq)]
pub enum PlanError {
    EmptyInput,
    NoGroups,
    TooLong,
    OutOfMemory,
}

fn decimal(value: i64, buffer: &mut [u8; 20]) -> &[u8] {
    let mut magnitude = value.unsigned_abs();
    let mut pos = buffer.len();
    loop {
        pos -= 1;
        buffer[pos] = b'0' + (magnitude % 10) as u8;
        magnitude /= 10;
        if magnitude == 0 {
            break;
        }
    }
    if value < 0 {
        pos -= 1;
        buffer[pos] = b'-';
    }
    &buffer[pos..]
}

/// Plan one batch. The byte budget excludes the prefix, suffix and their
/// separators. Newlines delimit complete groups of ASCII UID tokens.
pub fn plan(ids: &mut [i64], budget: i64) -> Result<Vec<u8>, PlanError> {
    if ids.is_empty() {
        return Err(PlanError::EmptyInput);
    }
    ids.sort_unstable();
    let mut output = Vec::new();
    let mut line_bytes = 0usize;
    for emit_ranges in [false, true] {
        let mut i = 0;
        while i < ids.len() {
            let mut first = ids[i];
            let mut last = first;
            i += 1;
            while i < ids.len() && (ids[i] == last || last.checked_add(1) == Some(ids[i])) {
                last = ids[i];
                i += 1;
            }
            // The legacy signed-ID grouper used -1 as its open-range sentinel.
            // A run starting with -1,0 lost -1 and used 0 as its range start.
            if first == -1 && last >= 0 {
                if last == 0 {
                    continue;
                }
                first = 0;
            }
            let is_range = last != first;
            if is_range != emit_ranges {
                continue;
            }

            let mut start_buf = [0; 20];
            let mut end_buf = [0; 20];
            let start = decimal(first, &mut start_buf);
            let end = if is_range { decimal(last, &mut end_buf) } else { &[] };
            let token_bytes = start.len() + usize::from(is_range) + end.len();
            if token_bytes as i64 > budget {
                return Err(PlanError::TooLong);
            }
            output.try_reserve(token_bytes + 1).map_err(|_| PlanError::OutOfMemory)?;
            if line_bytes != 0 {
                if line_bytes as i64 + 1 + token_bytes as i64 > budget {
                    output.push(b'\n');
                    line_bytes = 0;
                } else {
                    output.push(b',');
                    line_bytes += 1;
                }
            }
            output.extend_from_slice(start);
            if is_range {
                output.push(b':');
                output.extend_from_slice(end);
            }
            line_bytes += token_bytes;
        }
    }
    if output.is_empty() {
        return Err(PlanError::NoGroups);
    }
    Ok(output)
}

/// Build directly into desktop UTF-8 or Android UTF-16. One quoted query is
/// repeated across all five header fields, preserving non-ASCII code units.
pub fn uid_search<T: Copy + Eq + From<u8>>(
    query: Option<&[T]>, mode: i32, required: u32, forbidden: u32,
) -> Option<Vec<T>> {
    let fields: &[&'static [u8]] = match mode {
        0 => &[b" OR OR OR OR SUBJECT ", b" FROM ", b" TO ", b" CC ", b" BCC "],
        1 => &[b" TEXT "],
        2 if query.is_some() => &[b" HEADER MESSAGE-ID "],
        _ => return None,
    };
    let mut out = Vec::new();
    let size = query.map_or(0, |q| q.len()).checked_mul(2 * fields.len())?.checked_add(256)?;
    out.try_reserve_exact(size).ok()?;
    let ascii = |bytes: &'static [u8]| bytes.iter().copied().map(T::from);
    out.extend(ascii(b"UID SEARCH"));
    if let Some(q) = query {
        out.extend(ascii(fields[0]));
        let start = out.len();
        out.push(b'"'.into());
        for &c in q {
            if c == 0u8.into() || c == b'\r'.into() || c == b'\n'.into() { return None; }
            if c == b'"'.into() || c == b'\\'.into() { out.push(b'\\'.into()); }
            out.push(c);
        }
        out.push(b'"'.into());
        let end = out.len();
        for &field in &fields[1..] {
            out.extend(ascii(field));
            out.extend_from_within(start..end);
        }
    }
    // Ordered, three-bit flag identifiers. These are not enum ordinals.
    const FLAGS: [&[u8]; 6] = [b" DELETED", b" SEEN", b" ANSWERED", b" FLAGGED", b" DRAFT", b" RECENT"];
    for (mut bits, negated) in [(required, false), (forbidden, true)] {
        if bits >> 18 != 0 { return None; }
        while bits != 0 {
            if negated { out.extend(ascii(b" NOT")); }
            out.extend(ascii(*FLAGS.get(((bits & 7) as usize).checked_sub(1)?)?));
            bits >>= 3;
        }
    }
    Some(out)
}

#[cfg(test)]
mod search_tests {
    use super::*;

    #[test]
    fn text_headers_and_flags() {
        assert_eq!(uid_search(Some(&b"query"[..]), 1, 4, 1).unwrap(), b"UID SEARCH TEXT \"query\" FLAGGED NOT DELETED");
        assert_eq!(uid_search(Some(&b"query"[..]), 0, 0, 1).unwrap(),
            b"UID SEARCH OR OR OR OR SUBJECT \"query\" FROM \"query\" TO \"query\" CC \"query\" BCC \"query\" NOT DELETED");
        assert_eq!(uid_search::<u8>(None, 0, 2 | (3 << 3), 5 | (6 << 3)).unwrap(),
            b"UID SEARCH SEEN ANSWERED NOT DRAFT NOT RECENT");
        assert!(uid_search::<u8>(None, 2, 0, 0).is_none());
        assert!(uid_search::<u8>(None, 1, 7, 0).is_none());
    }

    #[test]
    fn quoted_utf16_and_invalid_line_breaks() {
        let q: Vec<u16> = "💌\\\"".encode_utf16().collect();
        let expected: Vec<u16> = "UID SEARCH HEADER MESSAGE-ID \"💌\\\\\\\"\"".encode_utf16().collect();
        assert_eq!(uid_search(Some(q.as_slice()), 2, 0, 0).unwrap(), expected);
        assert!(uid_search(Some(&b"line\r\nbreak"[..]), 1, 0, 0).is_none());
    }
}
