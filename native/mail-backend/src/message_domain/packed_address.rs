//! Legacy Address.pack framing, not RFC parsing or recipient selection.
//! No normalization, quote interpretation, validation or role inference.
//! The sentinels are two *units*, not ordinary punctuation. Android stores
//! arbitrary UTF-16; desktop callers retain their separate UTF-8 checks.
use alloc::vec::Vec;

fn delimiter<T: From<u8> + PartialEq>(input: &[T], separator: u8) -> Option<usize> {
    let marker = [T::from(separator), T::from(1)];
    input.windows(2).position(|w| w == marker.as_slice())
}

/// Like str::split: retain empty and trailing records, so desktop completeness
/// checks still reject malformed source data rather than silently retyping it.
pub fn records<T: From<u8> + PartialEq>(input: &[T]) -> impl Iterator<Item = &[T]> {
    split(input, true)
}

fn split<T: From<u8> + PartialEq>(input: &[T], keep_terminal: bool) -> impl Iterator<Item = &[T]> {
    let mut remaining = Some(input);
    core::iter::from_fn(move || {
        let tail = remaining.take()?;
        if !keep_terminal && tail.is_empty() { return None; }
        match delimiter(tail, b',') {
            None => Some(tail),
            Some(index) => {
                remaining = Some(&tail[index + 2..]);
                Some(&tail[..index])
            }
        }
    })
}

/// The old Android loop stopped when pairStartIndex == length, but retained
/// leading and interior empty tuples. A missing personal is not an empty one.
pub fn android_records(input: &[u16]) -> impl Iterator<Item = (&[u16], Option<&[u16]>)> {
    split(input, false).map(fields)
}

/// Allocate the Android output array from the record boundaries alone.
pub fn android_record_count(input: &[u16]) -> usize {
    split(input, false).count()
}

pub fn fields<T: From<u8> + PartialEq>(record: &[T]) -> (&[T], Option<&[T]>) {
    match delimiter(record, b';') {
        Some(i) => (&record[..i], Some(&record[i + 2..])),
        None => (record, None),
    }
}

/// The former Regex replacement used backslash as a replacement escape
/// before a quote, so the resulting unit was simply a quote, not a slash.
/// Use the actual record index: the first record can be empty.
pub fn append(output: &mut Vec<u16>, index: usize, address: &[u16], personal: Option<&[u16]>) -> Option<()> {
    let extra = address.len().checked_add(if index == 0 { 0 } else { 2 })?;
    let extra = match personal { None => extra, Some(name) => extra.checked_add(2)?.checked_add(name.len())? };
    if output.len().checked_add(extra)? > i32::MAX as usize { return None; }
    output.try_reserve(extra).ok()?;
    if index != 0 { output.extend([b',' as u16, 1]); }
    output.extend_from_slice(address);
    if let Some(name) = personal {
        output.extend([b';' as u16, 1]);
        output.extend_from_slice(name);
    }
    Some(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn units_not_unicode_scalars_and_no_quote_or_delimiter_repair() {
        let a = [0xd801, 0, 1, 44, 59];
        let label = [34, 92, 34, 0xdc00, 59, 1, 1];
        let mut raw = Vec::new();
        append(&mut raw, 0, &a, Some(&label)).unwrap();
        append(&mut raw, 1, &[98], None).unwrap();
        append(&mut raw, 2, &[99], Some(&[])).unwrap();
        assert_eq!(raw, [0xd801, 0, 1, 44, 59, 59, 1, 34, 92, 34, 0xdc00, 59, 1, 1,
            44, 1, 98, 44, 1, 99, 59, 1]);
        let parsed: Vec<_> = android_records(&raw).collect();
        assert_eq!(android_record_count(&raw), parsed.len());
        assert_eq!(parsed, [
            (a.as_slice(), Some(label.as_slice())), (&[98][..], None), (&[99][..], Some(&[][..])),
        ]);
    }

    #[test]
    fn preserve_platform_specific_trailing_empty_and_first_personal_separator() {
        let raw = b",\x01a;\x01;\x01b,\x01,\x01";
        let all: Vec<_> = records(raw).collect();
        assert_eq!(all, [b"".as_slice(), b"a;\x01;\x01b", b"", b""]);
        assert_eq!(fields(all[1]), (b"a".as_slice(), Some(b";\x01b".as_slice())));
        let stored: Vec<u16> = raw.iter().copied().map(u16::from).collect();
        let legacy: Vec<_> = android_records(&stored).collect();
        assert_eq!(legacy.len(), 3);
        assert_eq!(android_record_count(&stored), legacy.len());
        assert_eq!(legacy[0], (&[][..], None));
        assert_eq!(legacy[2], (&[][..], None));
        assert_eq!(android_records(&[]).count(), 0);
        assert_eq!(android_record_count(&[]), 0);
    }
}
