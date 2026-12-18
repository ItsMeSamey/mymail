//! Grouped row captions only. Outbound reply/forward subjects retain their
//! separate composer rules. Operate on platform UTF-16 without normalization.
use core::ops::Range;

fn starts(input: &[u16], word: &[u8]) -> bool {
    input.len() >= word.len() && input.iter().zip(word).all(|(&c, &expected)| {
        c == u16::from(expected) || c == u16::from(expected.to_ascii_uppercase())
            || (expected == 0xe9 && c == 0xc9)
    })
}

fn tag_len(s: &[u16]) -> Option<usize> {
    if s.first() != Some(&0x5b) { return None; }
    // The original Android case-insensitive [a-z] also folds long s and Kelvin sign.
    let n = s[1..].iter().take_while(|&&c| matches!(c,
        0x2d | 0x5f | 0x30..=0x39 | 0x41..=0x5a | 0x61..=0x7a | 0x17f | 0x212a)).count();
    (n > 0 && s[n + 1..].starts_with(&[0x5d, 0x20])).then_some(n + 3)
}

fn prefix(s: &[u16], digit: &mut impl FnMut(char) -> bool) -> Option<usize> {
    let mut i = if starts(s, b"fwd") { 3 }
        else if starts(s, b"re") || starts(s, b"fw") || starts(s, b"aw") { 2 }
        else if starts(s, b"r\xe9f.") { 4 }
        else { return None };
    if s.get(i) == Some(&0x5b) {
        i += 1;
        let first = i;
        while let Some(&c) = s.get(i) {
            if (0x30..=0x39).contains(&c) { i += 1; }
            else if c >= 128 {
                let ch = char::decode_utf16(s[i..].iter().copied()).next()?.ok()?;
                if !digit(ch) { break; }
                i += ch.len_utf16();
            } else { break; }
        }
        if i == first || s.get(i) != Some(&0x5d) { return None; }
        i += 1;
    }
    if matches!(s.get(i), Some(0x20 | 0xa0)) { i += 1; }
    if s.get(i) != Some(&0x3a) { return None; }
    i += 1;
    while s.get(i) == Some(&0x20) { i += 1; }
    Some(i)
}

/// Greedily consume adjacent reply markers, preserving one identical mailing
/// list tag. Stop at a changed tag or a marker that does not repeat the tag.
/// The callback only handles non-ASCII decimal digits in reply counters.
pub fn caption(s: &[u16], mut digit: impl FnMut(char) -> bool) -> Range<usize> {
    let mut replies = |mut i: usize| {
        while let Some(n) = prefix(&s[i..], &mut digit) { i += n; }
        i
    };
    let mut start = replies(0);
    if let Some(len) = tag_len(&s[start..]) {
        // A bracketed count followed by a space can itself be the first
        // match of the legacy list-tag grammar. Do not promote a later tag.
        if !(0..start).any(|i| tag_len(&s[i..]).is_some()) {
            let tag = &s[start..start + len];
            loop {
                let next = replies(start + len);
                if next == start + len || !s[next..].starts_with(tag) { break; }
                start = next;
            }
        }
    }
    // Preserve the legacy single-code-unit suffix guard and String.trim(),
    // including its deliberate distinction between ASCII space and NBSP.
    let mut end = s.len();
    if end - start <= 1 { start = 0; }
    while start < end && s[start] <= 0x20 { start += 1; }
    while start < end && s[end - 1] <= 0x20 { end -= 1; }
    start..end
}
