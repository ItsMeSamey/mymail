//! Incoming RFC 2047 words. Adapted from Mail's DecoderUtil and Apache James
//! mime4j (Apache License 2.0), including Mail's split-character and JIS rules.
use alloc::vec::Vec;
use core::{ffi::c_void, slice, str};

const QUESTION: u16 = b'?' as u16;
const EQUALS: u16 = b'=' as u16;

fn ascii_eq(text: &[u16], ascii: &[u8]) -> bool {
    text.len() == ascii.len() && ascii_prefix(text, ascii)
}

fn ascii_prefix(text: &[u16], ascii: &[u8]) -> bool {
    text.len() >= ascii.len() && text.iter().zip(ascii).all(|(&c, &b)| {
        c <= 127 && (c as u8).eq_ignore_ascii_case(&b)
    })
}

#[derive(PartialEq)]
enum Charset {
    Utf8,
    Ascii,
    Latin1,
    Platform(Vec<u16>),
}

impl Charset {
    fn common(name: &[u16]) -> Option<Self> {
        if ascii_eq(name, b"utf-8") {
            Some(Self::Utf8)
        } else if ascii_eq(name, b"us-ascii") || name == [b'0' as u16] {
            Some(Self::Ascii)
        } else if ascii_eq(name, b"iso-8859-1") {
            Some(Self::Latin1)
        } else {
            None
        }
    }

    fn reset_to_ascii(&self, data: &[u8]) -> bool {
        matches!(self, Self::Platform(name) if ascii_prefix(name, b"iso-2022-jp"))
            && data.ends_with(b"\x1b(B")
    }
}

struct Word<'a> {
    charset: &'a [u16],
    encoding: &'a [u16],
    text: &'a [u16],
    begin: usize,
    end: usize,
}

fn word(body: &[u16], pos: usize) -> Option<Word<'_>> {
    let begin = pos + body[pos..].windows(2).position(|s| s == [EQUALS, QUESTION])?;
    let name = begin + 2;
    let encoding = name + body[name..].iter().position(|&c| c == QUESTION)? + 1;
    let text = encoding + body[encoding..].iter().position(|&c| c == QUESTION)? + 1;
    let end = text + body[text..].windows(2).position(|s| s == [QUESTION, EQUALS])?;
    let charset = body[name..encoding - 1].split(|&c| c == b'*' as u16).next()?;
    Some(Word { charset, encoding: &body[encoding..text - 1], text: &body[text..end], begin, end: end + 2 })
}

// Okio accepts URL-safe digits and ignores MIME whitespace and trailing padding.
// Invalid words contribute zero bytes, including any valid prefix in the same word.
fn base64(input: &[u16], data: &mut Vec<u8>) {
    let start = data.len();
    let end = input.iter().rposition(|c| !matches!(c, 9 | 10 | 13 | 32 | 61));
    let mut bits = 0;
    let mut buffer = 0u16;
    for &ch in &input[..end.map_or(0, |i| i + 1)] {
        let digit = match ch {
            65..=90 => ch - 65,
            97..=122 => ch - 97 + 26,
            48..=57 => ch - 48 + 52,
            43 | 45 => 62,
            47 | 95 => 63,
            9 | 10 | 13 | 32 => continue,
            _ => { data.truncate(start); return; }
        };
        buffer = (buffer << 6) | digit;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            data.push((buffer >> bits) as u8);
        }
    }
    if bits == 6 { data.truncate(start); }
}

pub(crate) fn hex(c: impl Into<u16>) -> Option<u8> {
    let c: u16 = c.into();
    match c {
        48..=57 => Some((c - 48) as u8),
        65..=70 => Some((c - 65 + 10) as u8),
        97..=102 => Some((c - 97 + 10) as u8),
        _ => None,
    }
}

// Android hands non-graphic literals to its mime4j recovery callback. Byte
// callers have their own admission policy and keep literal octets unchanged.
pub(crate) fn quoted<T: Copy + Into<u16>>(text: &[T], out: &mut Vec<u8>, graphic_only: bool) -> Option<()> {
    let mut input = text.iter().copied().map(Into::<u16>::into);
    while let Some(ch) = input.next() {
        let b = match ch {
            95 => b' ',
            EQUALS => (hex(input.next()?)? << 4) | hex(input.next()?)?,
            33..=126 => ch as u8,
            _ if !graphic_only => u8::try_from(ch).ok()?,
            _ => return None,
        };
        out.push(b);
    }
    Some(())
}

type Chars = extern "C" fn(*mut c_void, *const u16, usize, *const u8, usize, *mut Vec<u16>) -> i32;
type UnusualQ = extern "C" fn(*mut c_void, *const u16, usize, *mut Vec<u8>) -> bool;

struct Platform {
    context: *mut c_void,
    chars: Chars,
    unusual_q: UnusualQ,
}

impl Platform {
    fn resolve(&self, name: &[u16]) -> Result<Option<Charset>, ()> {
        if let Some(charset) = Charset::common(name) { return Ok(Some(charset)); }
        let mut fixed = Vec::new();
        match (self.chars)(self.context, name.as_ptr(), name.len(), core::ptr::null(), 0, &mut fixed) {
            1 => Ok(Some(Charset::common(&fixed).unwrap_or(Charset::Platform(fixed)))),
            0 => Ok(None), // Mail could not read the message context for this word.
            _ => Err(()),
        }
    }

    fn flush(&self, charset: &Charset, data: &[u8], out: &mut Vec<u16>) -> Result<(), ()> {
        let utf8 = [117, 116, 102, 45, 56];
        let name: &[u16] = match charset {
            Charset::Utf8 => {
                if let Ok(text) = str::from_utf8(data) {
                    out.extend(text.encode_utf16());
                    return Ok(());
                }
                &utf8 // Preserve platform replacement boundaries for malformed input.
            }
            Charset::Ascii => {
                out.extend(data.iter().map(|&b| if b.is_ascii() { u16::from(b) } else { 0xfffd }));
                return Ok(());
            }
            Charset::Latin1 => { out.extend(data.iter().copied().map(u16::from)); return Ok(()); }
            Charset::Platform(name) => name,
        };
        match (self.chars)(self.context, name.as_ptr(), name.len(), data.as_ptr(), data.len(), out) {
            1 => Ok(()),
            _ => Err(()),
        }
    }
}

fn decode(body: &[u16], platform: Platform) -> Result<Vec<u16>, ()> {
    let mut out = Vec::with_capacity(body.len());
    let mut data = Vec::new();
    let mut pending: Option<(Charset, bool)> = None;
    let mut pos = 0;
    while let Some(word) = word(body, pos) {
        let charset = platform.resolve(word.charset)?;
        let b = ascii_eq(word.encoding, b"b");
        let current = charset.filter(|_| !word.text.is_empty() && (b || ascii_eq(word.encoding, b"q")));
        let sep = &body[pos..word.begin];
        let adjacent = pending.is_some() && current.is_some() && sep.iter().all(|c| matches!(c, 9 | 10 | 13 | 32));
        if let Some((last, last_b)) = &pending {
            if !adjacent || last_b != &b || Some(last) != current.as_ref() || last.reset_to_ascii(&data) {
                platform.flush(last, &data, &mut out)?;
                data.clear();
            }
        }
        if !adjacent { out.extend_from_slice(sep); }
        if let Some(charset) = current {
            if b {
                base64(word.text, &mut data);
            } else {
                let start = data.len();
                if quoted(word.text, &mut data, true).is_none() {
                    data.truncate(start);
                    if !(platform.unusual_q)(platform.context, word.text.as_ptr(), word.text.len(), &mut data) {
                        return Err(());
                    }
                }
            }
            pending = Some((charset, b));
        } else {
            pending = None;
            out.extend_from_slice(&body[word.begin..word.end]);
        }
        pos = word.end;
    }
    if let Some((last, _)) = pending { platform.flush(&last, &data, &mut out)?; }
    out.extend_from_slice(&body[pos..]);
    Ok(out)
}

// The JNI adapter invokes these sinks synchronously with borrowed array/string views.
#[no_mangle]
pub unsafe extern "C" fn mail_mime_append_chars(out: *mut Vec<u16>, p: *const u16, n: usize) {
    unsafe { (*out).extend_from_slice(slice::from_raw_parts(p, n)) };
}

#[no_mangle]
pub unsafe extern "C" fn mail_mime_append_bytes(out: *mut Vec<u8>, p: *const u8, n: usize) {
    unsafe { (*out).extend_from_slice(slice::from_raw_parts(p, n)) };
}

#[no_mangle]
pub unsafe extern "C" fn mail_mime_decode_words_v1(
    p: *const u16, n: usize, context: *mut c_void, chars: Chars, unusual_q: UnusualQ,
    finish: extern "C" fn(*mut c_void, *const u16, usize),
) {
    let body = unsafe { slice::from_raw_parts(p, n) };
    if let Ok(result) = decode(body, Platform { context, chars, unusual_q }) {
        finish(context, result.as_ptr(), result.len());
    }
}
