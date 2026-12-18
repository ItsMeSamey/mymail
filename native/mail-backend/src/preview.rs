//! Inbox preview operations on UTF-16 code units. The HTML parser runs between
//! prepare and finish for text/plain, and before both operations for text/html.
use crate::email_sections;
use alloc::{borrow::Cow, vec::Vec};
use core::ops::Range;

type Text<'a> = Cow<'a, [u16]>;
type Limited<T> = Result<T, ()>;
const LF: u16 = 10;
const CR: u16 = 13;
const SPACE: u16 = 32;
const DASH: u16 = 45;
const COLON: u16 = 58;
const QUOTE: u16 = 62;
const MAX_PREVIEW_LENGTH: usize = 512;
const SECTION: &[u16] = &[SPACE, 91, 0x2026, 93, SPACE];

fn append(out: &mut Vec<u16>, text: &[u16]) -> Limited<()> {
    out.try_reserve(text.len()).map_err(|_| ())?;
    out.extend_from_slice(text);
    Ok(())
}

// Keep input borrowed through each transformation until there is a match.
fn replace<'a>(
    text: Text<'a>,
    mut next: impl FnMut(&[u16], usize) -> Option<(Range<usize>, &'static [u16])>,
) -> Limited<Text<'a>> {
    let mut offset = 0;
    let mut result = Vec::new();
    while let Some((range, replacement)) = next(&text, offset) {
        append(&mut result, &text[offset..range.start])?;
        append(&mut result, replacement)?;
        offset = range.end;
    }
    if offset == 0 {
        return Ok(text);
    }
    append(&mut result, &text[offset..])?;
    Ok(Cow::Owned(result))
}

fn blank(u: u16) -> bool {
    matches!(u, 9..=13 | 28..=32 | 0xa0 | 0x1680 | 0x2000..=0x200a | 0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000)
}

// Android regexes use Unicode whitespace. JVM unit tests use ASCII by default.
fn space(u: u16, unicode: bool) -> bool {
    matches!(u, 9..=13 | 32) || (unicode && (u == 0x85 || (u > 32 && blank(u))))
}

fn terminator(u: u16, unicode: bool) -> bool {
    matches!(u, 10 | 13 | 0x85 | 0x2028 | 0x2029) || (unicode && matches!(u, 11 | 12))
}

fn quote_header(text: &[u16]) -> Option<usize> {
    let last = text.iter().rposition(|&u| u != LF)?;
    if text[last] != COLON {
        return None;
    }
    let mut newlines = 0;
    for i in (1..last).rev() {
        if text[i] == LF {
            newlines += 1;
        } else if newlines > 1 {
            return Some(i + 1);
        } else {
            newlines = 0;
        }
    }
    Some(0)
}

fn unquoted(text: Text<'_>) -> Limited<Text<'_>> {
    if !text.contains(&QUOTE) {
        return match quote_header(&text) {
            None => Ok(text),
            Some(end) => Ok(prefix(text, end)),
        };
    }
    let mut result = Vec::new();
    let mut first = true;
    let mut kept = false;
    // Usually an unquoted section is one contiguous range. The inherited
    // trailing-prefix behavior can yield a second span at the same depth.
    let mut pending: Option<Range<usize>> = None;
    let mut joined = Vec::new();
    let mut flush =
        |range: Option<Range<usize>>, joined: &mut Vec<u16>, first: bool| -> Limited<()> {
            let Some(range) = range else { return Ok(()) };
            let mut body = &text[range];
            if !joined.is_empty() {
                append(joined, body)?;
                body = joined;
            }
            let end = if first { quote_header(body) } else { None };
            if (first && end != Some(0)) || (!first && body.iter().any(|&u| !blank(u))) {
                if kept {
                    append(&mut result, SECTION)?;
                }
                append(&mut result, &body[..end.unwrap_or(body.len())])?;
                kept = true;
            }
            joined.clear();
            Ok(())
        };
    email_sections::scan(&text, |depth, _, range| {
        if depth == 0 {
            if let Some(last) = pending.replace(range) {
                append(&mut joined, &text[last])?;
            }
        } else {
            flush(pending.take(), &mut joined, first)?;
            first = false;
        }
        Ok(())
    })?;
    flush(pending, &mut joined, first)?;
    Ok(Cow::Owned(result))
}

fn prefix(text: Text<'_>, end: usize) -> Text<'_> {
    match text {
        Cow::Borrowed(s) => Cow::Borrowed(&s[..end]),
        Cow::Owned(mut v) => {
            v.truncate(end);
            Cow::Owned(v)
        }
    }
}

fn ascii_prefix(text: &[u16], ascii: &[u8]) -> bool {
    text.len() >= ascii.len() && text.iter().zip(ascii).all(|(&a, &b)| a == u16::from(b))
}

fn header_block(text: &[u16], start: usize, unicode: bool) -> Option<usize> {
    let mut i = start;
    while matches!(text.get(i).copied(), Some(9 | SPACE | DASH)) {
        i += 1;
    }
    let mut title = &b"original message"[..];
    while !title.is_empty() {
        let unit = *text.get(i)?;
        // The only non-ASCII Unicode case folds present in this title are
        // long S (s) and sharp S (ss).
        let folded = match unit {
            0xdf | 0x1e9e if unicode => &b"ss"[..],
            0x17f if unicode => &b"s"[..],
            _ => {
                if !u8::try_from(unit).ok()?.eq_ignore_ascii_case(&title[0]) {
                    return None;
                }
                &title[..1]
            }
        };
        title = title.strip_prefix(folded)?;
        i += 1;
    }
    while matches!(text.get(i).copied(), Some(9 | SPACE | DASH)) {
        i += 1;
    }
    if text.get(i) != Some(&LF) {
        return None;
    }
    i += 1;
    let header_start = i;
    loop {
        let mut j = i;
        while matches!(text.get(j).copied(), Some(9 | SPACE)) {
            j += 1;
        }
        let name = j;
        while matches!(text.get(j), Some(65..=90 | 97..=122 | 45))
            || (unicode && matches!(text.get(j), Some(0x17f | 0x212a)))
        {
            j += 1;
        }
        if name == j || text[name] == DASH || text.get(j) != Some(&COLON) {
            break;
        }
        while text.get(j).is_some_and(|&u| !terminator(u, unicode)) {
            j += 1;
        }
        if text.get(j) != Some(&LF) {
            break;
        }
        i = j + 1;
    }
    if i == header_start {
        return None;
    }
    while matches!(text.get(i).copied(), Some(9 | SPACE)) {
        i += 1;
    }
    Some(i + usize::from(text.get(i) == Some(&LF)))
}

fn artifacts(text: Text<'_>, unicode: bool) -> Limited<Text<'_>> {
    let first_content = text.iter().position(|&u| !blank(u)).unwrap_or(text.len());
    let last_content = text.iter().rposition(|&u| !blank(u)).unwrap_or(0);
    let text = if text.contains(&COLON) {
        replace(text, |s, offset| {
            let mut i = offset;
            while i < s.len() {
                if let Some(end) = (i == 0 || terminator(s[i - 1], unicode))
                    .then(|| header_block(s, i, unicode))
                    .flatten()
                {
                    let replacement = if first_content < i && last_content >= end {
                        SECTION
                    } else {
                        &[SPACE]
                    };
                    return Some((i..end, replacement));
                }
                i += 1;
            }
            None
        })?
    } else {
        text
    };
    if !text.iter().any(|&u| matches!(u, DASH | 61 | 95)) {
        return Ok(text);
    }
    let text = replace(text, |s, offset| {
        let mut i = offset;
        while i < s.len() {
            if (i == 0 || terminator(s[i - 1], unicode)) && s[i..].starts_with(&[DASH; 4]) {
                let mut end = i + 4;
                while s.get(end) == Some(&DASH) {
                    end += 1;
                }
                let mut after = end;
                while s.get(after).is_some_and(|&u| space(u, unicode)) {
                    after += 1;
                }
                if after == s.len() || terminator(s[after], unicode) {
                    return Some((i..after, &[]));
                }
                if let Some(nl) = s[end..after].iter().rposition(|&u| terminator(u, unicode)) {
                    let newline = end + nl;
                    let crlf = s[newline] == LF && newline > end && s[newline - 1] == CR;
                    return Some((i..newline - usize::from(crlf), &[]));
                }
                i = after;
            } else {
                i += 1;
            }
        }
        None
    })?;
    replace(text, |s, offset| {
        let mut i = offset;
        while i < s.len() {
            if !matches!(s[i], DASH | 61 | 95) {
                i += 1;
                continue;
            }
            let start = i;
            while s.get(i).is_some_and(|&u| matches!(u, DASH | 61 | 95)) {
                i += 1;
            }
            if i - start >= 30 {
                let mut before = start;
                while before > offset && space(s[before - 1], unicode) {
                    before -= 1;
                }
                while s.get(i).is_some_and(|&u| space(u, unicode)) {
                    i += 1;
                }
                return Some((before..i, &[SPACE]));
            }
        }
        None
    })
}

fn prepare(input: &[u16], unicode: bool) -> Limited<Text<'_>> {
    let text = replace(Cow::Borrowed(input), |s, offset| {
        let i = offset + s[offset..].iter().position(|&u| u == CR)?;
        Some((i..i + 1 + usize::from(s.get(i + 1) == Some(&LF)), &[LF]))
    })?;
    let end = if text.starts_with(&[DASH, DASH, SPACE, LF]) {
        0
    } else {
        text.windows(5)
            .position(|w| w == [LF, DASH, DASH, SPACE, LF])
            .unwrap_or(text.len())
    };
    artifacts(unquoted(prefix(text, end))?, unicode)
}

fn scheme(s: &[u16]) -> Option<usize> {
    if ascii_prefix(s, b"http://") {
        Some(7)
    } else if ascii_prefix(s, b"https://") {
        Some(8)
    } else {
        None
    }
}

fn parsed_url(s: &[u16], offset: usize, unicode: bool) -> Option<(Range<usize>, &'static [u16])> {
    let mut i = offset;
    while i < s.len() {
        let start = i;
        i += 1;
        if !matches!(s[start], 40 | 60) {
            continue;
        }
        let j = i + usize::from(s.get(i).is_some_and(|&u| space(u, unicode)));
        let Some(prefix) = scheme(&s[j..]) else {
            continue;
        };
        let body = j + prefix;
        let mut end = body;
        while s.get(end).is_some_and(|&u| !space(u, unicode)) {
            end += 1;
        }
        // Match the greedy \S+, then one character other than ')' or '>',
        // optional whitespace, and the closing delimiter. Java regexes count
        // a surrogate pair as one character.
        if end > body {
            let minimum = body
                + if matches!(s[body], 0xd800..=0xdbff)
                    && matches!(s.get(body + 1), Some(0xdc00..=0xdfff))
                {
                    2
                } else {
                    1
                };
            let limit = s.len().min(end.saturating_add(2));
            for p in (minimum + 1..=limit).rev() {
                if !matches!(s.get(p).copied(), Some(41 | QUOTE)) {
                    continue;
                }
                let prev = s[p - 1];
                if (p - 1 <= end && !matches!(prev, 41 | QUOTE))
                    || (space(prev, unicode)
                        && p >= minimum + 2
                        && p - 2 <= end
                        && !matches!(s[p - 2], 41 | QUOTE))
                {
                    return Some((start..p + 1, &[SPACE]));
                }
            }
            // A later opener within this non-whitespace run would need the
            // same closing delimiter. Keep its last unit in case it introduces
            // the optional whitespace before the next URL.
            i = end - 1;
        }
    }
    None
}

fn finish(text: Text<'_>, unicode: bool) -> Limited<Text<'_>> {
    let text = replace(text, |s, offset| parsed_url(s, offset, unicode))?;
    let text = replace(text, |s, offset| {
        let i = offset
            + s[offset..]
                .iter()
                .position(|u| matches!(u, 0x34f | 0x200b..=0x200d | 0xfeff))?;
        Some((i..i + 1, &[]))
    })?;
    let text = replace(text, |s, offset| {
        let mut i = offset;
        while i < s.len() {
            if let Some(n) = scheme(&s[i..]) {
                let start = i + n;
                let mut end = start;
                while s.get(end).is_some_and(|&u| !space(u, unicode)) {
                    end += 1;
                }
                if end != start {
                    return Some((i..end, &[46; 3]));
                }
            }
            i += 1;
        }
        None
    })?;
    let visible = |&u: &u16| !blank(u) && !space(u, unicode);
    let start = text.iter().position(visible).unwrap_or(text.len());
    let end = text.iter().rposition(visible).map_or(start, |i| i + 1);
    let mut out = Vec::new();
    out.try_reserve_exact((MAX_PREVIEW_LENGTH + 1).min(end - start))
        .map_err(|_| ())?;
    let mut in_space = false;
    for &unit in &text[start..end] {
        let whitespace = space(unit, unicode);
        if !whitespace || !in_space {
            out.push(if whitespace { SPACE } else { unit });
            if out.len() > MAX_PREVIEW_LENGTH {
                out.truncate(MAX_PREVIEW_LENGTH - 1);
                out.push(0x2026);
                break;
            }
        }
        in_space = whitespace;
    }
    Ok(Cow::Owned(out))
}

#[cfg(any(feature = "html-conversion", feature = "inbox-preview"))]
fn utf16(text: &str, max_units: usize) -> Option<Vec<u16>> {
    let count = text.encode_utf16().count();
    if count > max_units { return None; }
    let mut out = Vec::new();
    out.try_reserve_exact(count).ok()?;
    out.extend(text.encode_utf16());
    Some(out)
}

#[cfg(any(feature = "html-conversion", feature = "inbox-preview"))]
fn projected(visible: Text<'_>, html: bool, unicode: bool) -> Option<Vec<u16>> {
    let cleaned = if html { prepare(&visible, unicode) } else { artifacts(visible, unicode) };
    Some(finish(cleaned.ok()?, unicode).ok()?.into_owned())
}

/// Own the parser input so JNI releases its UTF-16 view before HTML5 parsing.
#[cfg(feature = "html-conversion")]
pub struct AndroidPreview {
    markup: alloc::string::String,
    html: bool,
    unicode: bool,
}

#[cfg(feature = "html-conversion")]
impl AndroidPreview {
    pub fn new(input: &[u16], html: bool, unicode: bool) -> Option<Self> {
        // Preserve raw code units through plaintext cleanup. Only the original
        // HtmlConverter boundary replaces malformed surrogate sequences.
        let source = if html { Cow::Borrowed(input) } else { prepare(input, unicode).ok()? };
        i32::try_from(source.len()).ok()?;
        let markup = alloc::string::String::from_utf16_lossy(&source);
        Some(Self { markup, html, unicode })
    }

    pub fn render(self) -> Option<Vec<u16>> {
        // Even plain prose needs Android's handling of e.g. soft hyphens.
        let text = crate::html_conversion::html_to_text(&self.markup);
        drop(self.markup);
        let visible = utf16(&text, i32::MAX as usize)?;
        drop(text);
        projected(Cow::Owned(visible), self.html, self.unicode)
    }
}

/// A preview of decoded mirror content. The host supplies its existing inert HTML
/// projector, never a WebView, resource loader or second MIME/markup parser.
#[cfg(feature = "inbox-preview")]
pub fn inbox_text(
    text: &str, html: bool, visible_html: impl FnOnce(&str) -> Option<alloc::string::String>,
) -> Option<alloc::string::String> {
    use alloc::string::String;
    let mut result = if html {
        let visible = utf16(&visible_html(text)?, usize::MAX)?;
        projected(Cow::Owned(visible), true, true)?
    } else {
        let input = utf16(text, usize::MAX)?;
        let prepared = prepare(&input, true).ok()?;
        // Plain prose needs no HTML parse. For markup/entities follow the same
        // prepare → visible text → finish order as the Android extractor.
        let visible = if prepared.iter().any(|&u| u == 60 || u == 38) {
            let markup = String::from_utf16(&prepared).ok()?;
            drop(prepared);
            Cow::Owned(utf16(&visible_html(&markup)?, usize::MAX)?)
        } else { prepared };
        projected(visible, false, true)?
    };
    // finish() budgets Java code units; do not display a replacement glyph if
    // its ellipsis split a valid UTF-8 caller’s final supplementary character.
    if let [.., 0xd800..=0xdbff, 0x2026] = result.as_slice() {
        result.truncate(result.len() - 2);
        result.push(0x2026);
    }
    String::from_utf16(&result).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn units(s: &str) -> Vec<u16> {
        s.encode_utf16().collect()
    }

    #[cfg(feature = "html-conversion")]
    #[test]
    fn android_matches_the_prior_utf16_and_html_boundaries() {
        use alloc::string::String;
        let edge = "a".repeat(510) + "💌tail";
        for input in [
            units(&edge), units("a\u{ad}b\0c"), units("x\u{2003}y\n-- \nsig"),
            units("first<br>&gt; quoted"), units("A &amp; B\r\n\r\n> earlier"),
            units("<a href='https://example.invalid/'>link</a>"),
            alloc::vec![0xd800, 97, 0xdc00, 10, 45, 45, 32, 10, 0xd800],
        ] {
            for html in [false, true] {
                for unicode in [false, true] {
                    let source = if html { input.clone() } else { prepare(&input, unicode).unwrap().into_owned() };
                    let visible = units(&crate::html_conversion::html_to_text(&String::from_utf16_lossy(&source)));
                    let old = if html { prepare(&visible, unicode) } else { artifacts(Cow::Borrowed(&visible), unicode) };
                    let expected = finish(old.unwrap(), unicode).unwrap();
                    let actual = AndroidPreview::new(&input, html, unicode).unwrap().render().unwrap();
                    assert_eq!(actual.as_slice(), expected.as_ref());
                }
            }
        }
    }

    #[cfg(feature = "inbox-preview")]
    #[test]
    fn native_inbox_excerpts_share_android_cleanup_without_splitting_a_scalar() {
        use alloc::string::String;
        let no_markup = |_: &str| -> Option<String> { panic!("plain text reached renderer") };
        let reply = "שָׁלוֹם 💌\r\n\r\n> earlier\r\n-- \r\nend";
        assert_eq!(inbox_text(reply, false, no_markup).as_deref(), Some("שָׁלוֹם 💌"));
        assert_eq!(inbox_text("-- \r\nsig", false, no_markup).as_deref(), Some(""));
        let edge = "a".repeat(510) + "💌tail";
        assert_eq!(inbox_text(&edge, false, no_markup), Some("a".repeat(510) + "…"));
        let projected = inbox_text("A &amp; B\n-- \nsig", false, |s| {
            assert_eq!(s, "A &amp; B");
            Some(String::from("A & B"))
        });
        assert_eq!(projected.as_deref(), Some("A & B"));
        assert_eq!(inbox_text("<p>unprojectable</p>", true, |_| None), None);
    }

    #[test]
    fn android_forwarded_headers_use_unicode_regex_rules() {
        let text = units("שלום\u{b}---Original Meßage---\nKey: old\n\nمرحبا");
        let android = prepare(&text, true).and_then(|s| finish(s, true)).unwrap();
        assert_eq!(&*android, units("שלום […] مرحبا"));
        let jvm = prepare(&text, false)
            .and_then(|s| finish(s, false))
            .unwrap();
        assert_eq!(&*jvm, units("שלום ---Original Meßage--- Key: old مرحبا"));
    }

    #[test]
    fn whitespace_and_url_removal_preserve_surrounding_direction_marks() {
        let text = units(
            "\u{85}\u{200f}שלום\u{2007}https://abc\u{2007}( http://img )\u{200c}🙂\u{200e}\u{85}",
        );
        assert_eq!(
            &*finish(Cow::Borrowed(&text), true).unwrap(),
            units("\u{200f}שלום ... 🙂\u{200e}")
        );
    }

    #[test]
    fn limit_counts_utf16_units_after_cleanup() {
        let mut data = alloc::vec![97; 510];
        data.extend_from_slice(&[0xd83d, 0xde00]);
        assert_eq!(&*finish(Cow::Borrowed(&data), false).unwrap(), data);
        data.push(98);
        let output = finish(Cow::Borrowed(&data), false).unwrap();
        // String.substring(0, 511) can leave an unpaired high surrogate.
        assert_eq!(&output[510..], &[0xd83d, 0x2026]);
    }

    #[test]
    fn section_and_signature_cleanup_precedes_html_conversion() {
        let text = units("Reply\r\n\r\nAlice wrote:\r\n > one\r\n<b>two</b>\r\n-- \r\nsignature");
        assert_eq!(
            &*prepare(&text, false).unwrap(),
            units("Reply […] <b>two</b>")
        );
    }
}
