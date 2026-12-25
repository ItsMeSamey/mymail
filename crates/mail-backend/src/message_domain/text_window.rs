//! Budget and page a host's immutable decoded MIME text without recoding it.
//! The page addresses the original UTF-16 units; malformed units are rejected,
//! not replaced. A size-only caller may separately choose its platform's replacement.

pub const WINDOW: usize = 4096;
const MAX_PAGE: i32 = 8192;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Query {
    Validate,
    Page { offset: i32, limit: i32 },
    Utf8Length,
    JsonPrefix { offset: i32, room: i32 },
}

#[derive(Debug, Eq, PartialEq)]
pub enum Receipt {
    Valid,
    Page { start: usize, end: usize, more: bool },
    Utf8Length(u64),
    JsonPrefix(Option<(usize, i32)>),
}

#[derive(Debug, Eq, PartialEq)]
pub enum Error {
    Unicode,
    Page,
    Offset,
}

/// The host supplies exact, non-overlapping regions. None denotes a source
/// failure (such as a pending platform exception), not an invalid text value.
pub fn inspect(
    len: usize,
    query: Query,
    mut read: impl FnMut(usize, &mut [u16]) -> bool,
) -> Option<Result<Receipt, Error>> {
    let mut units = [0u16; WINDOW];
    // Result paging admits at most 2048 scalars, thus at most one UTF-16 window.
    if let Query::JsonPrefix { offset, room } = query {
        let Some(page) = units.get_mut(..len) else { return Some(Err(Error::Page)); };
        if !page.is_empty() && !read(0, page) { return None; }
        return Some(json_prefix(page, offset, room).map(Receipt::JsonPrefix));
    }
    let requested = match query {
        Query::Page { offset, limit } if offset >= 0 && (1..=MAX_PAGE).contains(&limit) =>
            Some((offset as usize, (offset as usize).checked_add(limit as usize)?)),
        _ => None,
    };
    let count_bytes = query == Query::Utf8Length;
    let mut boundaries = (len, len);
    let mut scalars = 0;
    let mut utf8 = 0;
    let mut high = false;
    for base in (0..len).step_by(WINDOW) {
        let region = &mut units[..(len - base).min(WINDOW)];
        if !read(base, region) { return None; }
        for (index, &unit) in region.iter().enumerate() {
            if high {
                if !(0xdc00..=0xdfff).contains(&unit) { return Some(Err(Error::Unicode)); }
                high = false;
                scalars += 1;
                if count_bytes { utf8 += 4; }
                continue;
            }
            if let Some((start, end)) = requested {
                if scalars == start { boundaries.0 = base + index; }
                if scalars == end { boundaries.1 = base + index; }
            }
            match unit {
                0xd800..=0xdbff => { high = true; continue; }
                0xdc00..=0xdfff => return Some(Err(Error::Unicode)),
                _ => {}
            }
            scalars += 1;
            if count_bytes {
                utf8 += if unit <= 0x7f { 1 } else if unit <= 0x7ff { 2 } else { 3 };
            }
        }
    }
    if high { return Some(Err(Error::Unicode)); }
    Some(match query {
        Query::JsonPrefix { .. } => Err(Error::Page),
        Query::Validate => Ok(Receipt::Valid),
        Query::Utf8Length => Ok(Receipt::Utf8Length(utf8)),
        Query::Page { .. } => match requested {
            None => Err(Error::Page),
            Some((start, _)) if start > scalars => Err(Error::Offset),
            Some((_, end)) => Ok(Receipt::Page {
                start: boundaries.0,
                end: boundaries.1,
                more: scalars > end,
            }),
        },
    })
}

/// A complete backend page already failed the host's exact envelope check.
/// Return only a proper prefix, with the *absolute* code-point continuation.
/// The room covers escaped string content (not quotes) and the decimal cursor.
/// Validate even a suffix that will not be returned.
fn json_prefix(units: &[u16], offset: i32, room: i32) -> Result<Option<(usize, i32)>, Error> {
    if offset < 0 || room < 0 { return Err(Error::Page); }
    let mut bytes = 0u32; // at most six bytes per unit in one bounded window
    let mut end = 0;
    let mut next = offset;
    let mut best = None;
    for scalar in char::decode_utf16(units.iter().copied()) {
        let c = scalar.map_err(|_| Error::Unicode)?;
        next = next.checked_add(1).ok_or(Error::Offset)?;
        end += c.len_utf16();
        // Moshi 1.15.2 JsonUtf8Writer.string; all other scalars are ordinary Okio UTF-8.
        bytes += match c {
            '"' | '\\' | '\t' | '\n' | '\r' | '\u{8}' | '\u{c}' => 2,
            '\0'..='\u{1f}' | '\u{2028}' | '\u{2029}' => 6,
            _ => c.len_utf8() as u32,
        };
        if end < units.len() && bytes + 1 + next.ilog10() <= room as u32 {
            best = Some((end, next));
        }
    }
    Ok(best)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::{vec, vec::Vec};

    fn from_units(units: &[u16], query: Query) -> Result<Receipt, Error> {
        inspect(units.len(), query, |offset, target| {
            target.copy_from_slice(&units[offset..offset + target.len()]);
            true
        }).unwrap()
    }

    #[test]
    fn scalar_window_can_cross_region_boundaries_without_moving_the_host_offset() {
        let mut units = vec![b'x' as u16; WINDOW - 1];
        units.extend([0xd800, 0xdc00, b'z' as u16]);
        assert_eq!(from_units(&units, Query::Page { offset: WINDOW as i32 - 1, limit: 1 }),
            Ok(Receipt::Page { start: WINDOW - 1, end: WINDOW + 1, more: true }));
        assert_eq!(from_units(&units, Query::Page { offset: WINDOW as i32, limit: 2 }),
            Ok(Receipt::Page { start: WINDOW + 1, end: WINDOW + 2, more: false }));
        assert_eq!(from_units(&units, Query::Page { offset: WINDOW as i32 + 1, limit: 1 }),
            Ok(Receipt::Page { start: WINDOW + 2, end: WINDOW + 2, more: false }));
        assert_eq!(from_units(&units, Query::Utf8Length), Ok(Receipt::Utf8Length(WINDOW as u64 + 4)));
    }

    #[test]
    fn json_prefix_counts_cursor_digits_and_utf16_without_ever_granting_a_whole_page() {
        let input = "😀x\u{2029}z".encode_utf16().collect::<Vec<_>>();
        let plan = |room| from_units(&input, Query::JsonPrefix { offset: 8, room });
        assert_eq!(plan(4), Ok(Receipt::JsonPrefix(None)));
        assert_eq!(plan(5), Ok(Receipt::JsonPrefix(Some((2, 9)))));
        assert_eq!(plan(6), plan(5));
        assert_eq!(plan(7), Ok(Receipt::JsonPrefix(Some((3, 10)))));
        assert_eq!(plan(13), Ok(Receipt::JsonPrefix(Some((4, 11)))));
        assert_eq!(plan(256), plan(13));
        let query = Query::JsonPrefix { offset: 0, room: 2 };
        assert_eq!(from_units(&[97, 98, 0xd800], query), Err(Error::Unicode));
        assert_eq!(from_units(&[97, 98, 0xdc00], query), Err(Error::Unicode));
        assert_eq!(from_units(&[97, 98], Query::JsonPrefix { offset: i32::MAX - 1, room: 12 }),
            Err(Error::Offset));
        assert_eq!(inspect(WINDOW + 1, query, |_, _| panic!("oversize must not be read")), Some(Err(Error::Page)));
        assert_eq!(inspect(2, query, |_, _| false), None);
    }

    #[test]
    fn malformed_text_precedes_bad_page_arguments_and_size_does_not_guess_replacements() {
        let mut units = vec![b'x' as u16; WINDOW - 1];
        units.extend([0xd800, 0xe000]);
        assert_eq!(from_units(&units, Query::Page { offset: -1, limit: 0 }), Err(Error::Unicode));
        assert_eq!(from_units(&units, Query::Utf8Length), Err(Error::Unicode));
        assert_eq!(from_units(&[0xdc00], Query::Validate), Err(Error::Unicode));
        assert_eq!(from_units(&[0xd800], Query::Validate), Err(Error::Unicode));
        assert_eq!(from_units(&[], Query::Page { offset: 0, limit: 0 }), Err(Error::Page));
        assert_eq!(from_units(&[], Query::Page { offset: 1, limit: 1 }), Err(Error::Offset));
        assert_eq!(from_units(&[], Query::Page { offset: 0, limit: 1 }),
            Ok(Receipt::Page { start: 0, end: 0, more: false }));
        let well_formed = "A\0¢€😀".encode_utf16().collect::<Vec<_>>();
        assert_eq!(from_units(&well_formed, Query::Utf8Length), Ok(Receipt::Utf8Length(11)));
    }
}
