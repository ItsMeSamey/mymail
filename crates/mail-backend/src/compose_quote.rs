//! Compose quotes preserve source text in the platform's own encoding.
use alloc::{string::String, vec::Vec};

#[cfg(feature = "html-conversion")]
pub mod html;

const CRLF: &[u16] = &[13, 10];

/// Android MIME editor text is CRLF, not the LF-normalized reader text.
/// Return the original UTF-16 endpoint so no signature-free copy is needed.
pub fn reply_end(text: &[u16]) -> usize {
    const DIVIDER: &[u16] = &[13, 10, 45, 45, 32, 13, 10];
    text.windows(DIVIDER.len()).position(|part| part == DIVIDER)
        .map_or(text.len(), |start| start + CRLF.len())
}

pub fn reply_body(text: &[u16], strip: bool) -> &[u16] {
    if strip { &text[..reply_end(text)] } else { text }
}

/// HEADER style: localized labels, raw display values, and unmodified body.
/// A present but empty subject still emits a label and one trailing space.
pub fn header_quote(
    separator: &[u16], from: (&[u16], &[u16]), date: (&[u16], &[u16]),
    to: (&[u16], &[u16]), cc: (&[u16], &[u16]), subject: (&[u16], Option<&[u16]>),
    body: &[u16],
) -> Result<Vec<u16>, ()> {
    let fields = [from, date, to, cc].into_iter().filter(|(_, value)| !value.is_empty())
        .chain(subject.1.map(|value| (subject.0, value)));
    header_lines(separator, fields, body)
}

pub(crate) fn header_lines<'a>(
    separator: &'a [u16], fields: impl Iterator<Item = (&'a [u16], &'a [u16])> + Clone, body: &'a [u16],
) -> Result<Vec<u16>, ()> {
    labeled_lines(Some(separator), fields, body, CRLF)
}

/// User-invoked share projection. The only fields are the public display
/// envelope slots. No blind recipients or message body enter this policy.
pub fn share_header(
    subject: (&[u16], Option<&[u16]>), date: (&[u16], &[u16]), from: (&[u16], &[u16]),
    to: (&[u16], &[u16]), cc: (&[u16], &[u16]),
) -> Result<Vec<u16>, ()> {
    let fields = subject.1.into_iter().map(|value| (subject.0, value))
        .chain([date, from, to, cc].into_iter().filter(|(_, value)| !value.is_empty()));
    labeled_lines(None, fields, &[], &[10])
}

fn labeled_lines<'a>(
    separator: Option<&'a [u16]>, fields: impl Iterator<Item = (&'a [u16], &'a [u16])> + Clone,
    body: &'a [u16], newline: &'a [u16],
) -> Result<Vec<u16>, ()> {
    let pieces = labeled_pieces(separator, fields, body, newline, &[32]);
    let size = pieces.clone().fold(0usize, |n, piece| n.saturating_add(piece.len()));
    let mut out = output(size)?;
    for piece in pieces { out.extend_from_slice(piece); }
    Ok(out)
}

fn labeled_pieces<'a, T: ?Sized>(
    separator: Option<&'a T>, fields: impl Iterator<Item = (&'a T, &'a T)> + Clone,
    body: &'a T, newline: &'a T, space: &'a T,
) -> impl Iterator<Item = &'a T> + Clone {
    separator.into_iter().flat_map(move |separator| [newline, separator, newline])
        .chain(fields.flat_map(move |(label, value)| [label, space, value, newline]))
        .chain([newline, body])
}

/// Already-admitted desktop display values, in the historical order. This
/// differs from MIME quotes only in encoding and the generated newline.
pub fn displayed_header_quote<'a>(
    separator: &'a str, fields: impl Iterator<Item = (&'a str, &'a str)> + Clone, body: &'a str,
) -> String {
    let pieces = labeled_pieces(Some(separator), fields, body, "\n", " ");
    let size = pieces.clone().fold(0usize, |n, piece| n.saturating_add(piece.len()));
    let mut out = String::with_capacity(size);
    for piece in pieces { out.push_str(piece); }
    out
}

#[test]
fn explicit_share_header_keeps_legacy_lf_order_and_empty_subject() {
    let label = |s: &str| s.encode_utf16().collect::<Vec<_>>();
    let subject = label("Subject:");
    let date = label("Date:");
    let sender = label("From:");
    let to = label("To:");
    let cc = label("Cc:");
    let out = share_header((&subject, Some(&[])), (&date, &label("Yesterday")), (&sender, &label("A")),
        (&to, &[]), (&cc, &label("C"))).unwrap();
    let expected = label("Subject: \nDate: Yesterday\nFrom: A\nCc: C\n\n");
    assert_eq!(out, expected);
    assert_eq!(share_header((&subject, None), (&[], &[]), (&[], &[]), (&[], &[]), (&[], &[])).unwrap(), [10]);
}

/// Apply Mail's plain-text reply signature rule to the reader's LF-normalized
/// text. Like TextSignatureRemover, require a preceding *and* following line
/// break; keep the preceding break. Forwarded or rendered HTML is not input.
pub fn plain_reply_text(displayed: &str) -> &str {
    displayed.find("\n-- \n").map_or(displayed, |at| &displayed[..at + 1])
}

/// The original multiline caret differs between Java Pattern and Android ICU.
#[derive(Clone, Copy)]
pub struct LineRules {
    pub prefix_empty: bool,
    pub vertical_breaks: bool,
}

fn prefix_starts(
    text: impl Iterator<Item = (usize, u32)>, rules: LineRules,
) -> impl Iterator<Item = usize> {
    let mut previous = None;
    text.filter_map(move |(at, current)| {
        let starts = match previous.replace(current) {
            Some(10 | 0x85 | 0x2028 | 0x2029) => true,
            Some(13) => current != 10,
            Some(11 | 12) => rules.vertical_breaks,
            _ => false,
        };
        starts.then_some(at)
    })
}

fn output(size: usize) -> Result<Vec<u16>, ()> {
    if size > i32::MAX as usize {
        return Err(());
    }
    let mut out = Vec::new();
    out.try_reserve_exact(size).map_err(|_| ())?;
    Ok(out)
}

pub fn prefix_quote(
    attribution: &[u16],
    body: &[u16],
    prefix: &[u16],
    rules: LineRules,
) -> Result<Vec<u16>, ()> {
    let starts = || prefix_starts(body.iter().copied().map(u32::from).enumerate(), rules);
    let first = !body.is_empty() || rules.prefix_empty;
    let count = if prefix.is_empty() {
        0
    } else {
        starts().count() + usize::from(first)
    };
    let size = attribution.len()
        .saturating_add(2)
        .saturating_add(body.len())
        .saturating_add(count.saturating_mul(prefix.len()));
    let mut out = output(size)?;
    out.extend_from_slice(attribution);
    out.extend_from_slice(CRLF);
    if count > 0 {
        out.extend_from_slice(prefix);
        let mut previous = 0;
        for index in starts() {
            out.extend_from_slice(&body[previous..index]);
            out.extend_from_slice(prefix);
            previous = index;
        }
        out.extend_from_slice(&body[previous..]);
    } else {
        out.extend_from_slice(body);
    }
    Ok(out)
}

/// Keep the desktop editor's LF intro and the original UTF-8 body. No UTF-16
/// roundtrip or removal of a generated CR from the finished quote is needed.
pub fn displayed_prefix_quote(attribution: Option<&str>, body: &str) -> Result<String, ()> {
    let rules = LineRules { prefix_empty: false, vertical_breaks: true };
    let starts = || prefix_starts(body.char_indices().map(|(at, c)| (at, u32::from(c))), rules);
    let head = attribution.map_or(2, |value| value.len().saturating_add(3));
    let count = usize::from(!body.is_empty()) + starts().count();
    let size = head.saturating_add(body.len()).saturating_add(count);
    let mut out = String::new();
    out.try_reserve_exact(size).map_err(|_| ())?;
    out.push_str("\n\n");
    if let Some(value) = attribution {
        out.push_str(value);
        out.push('\n');
    }
    if !body.is_empty() {
        out.push('>');
        let mut previous = 0;
        for index in starts() {
            out.push_str(&body[previous..index]);
            out.push('>');
            previous = index;
        }
        out.push_str(&body[previous..]);
    }
    Ok(out)
}

#[test]
fn display_prefix_uses_the_same_line_boundaries_in_its_original_encoding() {
    let rules = LineRules { prefix_empty: false, vertical_breaks: true };
    for body in ["", "one\nafter\n", "\r\n", "🙂\r\n\r界\u{85}\u{2028}e\u{301}\u{2029}\x0b\x0cend"] {
        let units = body.encode_utf16().collect::<Vec<_>>();
        for attribution in [None, Some("書いた人 wrote:")] {
            let mut intro = Vec::new();
            if let Some(value) = attribution {
                intro.extend([10, 10]);
                intro.extend(value.encode_utf16());
            }
            let mut legacy = prefix_quote(&intro, &units, &[62], rules).unwrap();
            if intro.is_empty() { legacy[0] = 10; } else { legacy.remove(intro.len()); }
            assert_eq!(displayed_prefix_quote(attribution, body).unwrap(), String::from_utf16(&legacy).unwrap());
        }
    }
}

#[test]
fn display_header_keeps_the_empty_subject_and_changes_no_body_line_endings() {
    let output = displayed_header_quote("Original", [("From:", "隊列"), ("Subject:", "")].into_iter(), "a\r\nb\n🙂");
    assert_eq!(output, "\nOriginal\nFrom: 隊列\nSubject: \n\na\r\nb\n🙂");
    assert_eq!(displayed_header_quote("Original", core::iter::empty(), ""), "\nOriginal\n\n");
}

fn tag_starts(text: &[u16], tag: &[u8]) -> bool {
    text.len() >= tag.len() && text.iter().zip(tag).all(|(&u, &b)| {
        u == u16::from(b) || (b.is_ascii_lowercase() && u == u16::from(b.to_ascii_uppercase()))
    })
}

fn tag_space(u: u16, unicode: bool) -> bool {
    matches!(u, 9..=13 | 32) || (unicode && matches!(u, 0x85 | 0xa0 | 0x1680 | 0x2000..=0x200a |
        0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000))
}

#[repr(i32)]
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum HtmlWrapper {
    None,
    AddHead,
    Fragment,
}

/// Offsets refer to the unmodified source. The caller inserts the wrapper markup
/// at header and updates the footer by the inserted length when necessary.
pub fn html_insertion(content: &[u16], unicode_space: bool) -> (HtmlWrapper, usize, usize) {
    if content.is_empty() {
        return (HtmlWrapper::None, 0, 0);
    }
    let mut opening = [None; 3];
    let mut body_end = None;
    let mut html_end = None;
    for (index, _) in content.iter().enumerate().filter(|(_, u)| **u == 60) {
        let tail = &content[index + 1..];
        if tag_starts(tail, b"/body>") {
            body_end = Some(index);
            continue;
        }
        if tag_starts(tail, b"/html>") {
            html_end = Some(index);
            continue;
        }
        for (tag, point) in [b"body", b"head", b"html"].into_iter().zip(&mut opening) {
            if point.is_some() || !tag_starts(tail, tag) {
                continue;
            }
            let after = &tail[tag.len()..];
            match after.first() {
                Some(62) => *point = Some(index + tag.len() + 2),
                Some(&u) if tag_space(u, unicode_space) => {
                    // A missing '>' also precludes any further complete tag.
                    let Some(end) = after.iter().position(|&u| u == 62) else {
                        return placement(opening, body_end, html_end, content.len());
                    };
                    *point = Some(index + tag.len() + 2 + end);
                }
                _ => {}
            }
            break;
        }
    }
    placement(opening, body_end, html_end, content.len())
}

fn placement(
    opening: [Option<usize>; 3],
    body_end: Option<usize>,
    html_end: Option<usize>,
    len: usize,
) -> (HtmlWrapper, usize, usize) {
    if let Some(header) = opening[0].or(opening[1]) {
        (HtmlWrapper::None, header, body_end.or(html_end).unwrap_or(len))
    } else if let Some(header) = opening[2] {
        (HtmlWrapper::AddHead, header, body_end.or(html_end).unwrap_or(len))
    } else {
        // The appended </html> wins over any </html> within a fragment.
        (HtmlWrapper::Fragment, 0, body_end.unwrap_or(len))
    }
}
