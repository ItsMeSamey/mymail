//! Compose quotes preserve original UTF-16 units, including isolated surrogates.
use alloc::vec::Vec;
use core::{ffi::c_void, slice};

const CRLF: &[u16] = &[13, 10];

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

fn line_start(body: &[u16], index: usize, rules: LineRules) -> bool {
    match body[index - 1] {
        10 | 0x85 | 0x2028 | 0x2029 => true,
        13 => body[index] != 10,
        11 | 12 => rules.vertical_breaks,
        _ => false,
    }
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
    let starts = || (1..body.len()).filter(|&index| line_start(body, index, rules));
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

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Span {
    data: *const u16,
    len: usize,
}

impl Span {
    // The adapter keeps every Java string pinned throughout the call.
    unsafe fn units(&self) -> &[u16] {
        unsafe { slice::from_raw_parts(self.data, self.len) }
    }
}

type Finish = extern "C" fn(*mut c_void, *const u16, usize);

#[no_mangle]
pub unsafe extern "C" fn mail_prefix_quote_v1(
    attribution: Span,
    body: Span,
    prefix: Span,
    flags: i32,
    context: *mut c_void,
    finish: Finish,
) -> bool {
    let rules = LineRules {
        prefix_empty: flags & 1 != 0,
        vertical_breaks: flags & 2 != 0,
    };
    let result = unsafe { prefix_quote(attribution.units(), body.units(), prefix.units(), rules) };
    let Ok(out) = result else { return false };
    finish(context, out.as_ptr(), out.len());
    true
}

#[no_mangle]
pub unsafe extern "C" fn mail_quote_html_points_v1(
    content: Span,
    unicode_space: bool,
    out: *mut i32,
) {
    let (wrapper, header, footer) = html_insertion(unsafe { content.units() }, unicode_space);
    let offsets = [wrapper as i32, header as i32, footer as i32];
    unsafe { slice::from_raw_parts_mut(out, offsets.len()) }.copy_from_slice(&offsets);
}
