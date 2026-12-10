//! Read format=flowed using the same MIME parameter and RFC 3676 backends as Android.
use std::{borrow::Cow, ffi::c_void, slice};
use crate::body_decode::Utf32;
use encoding_rs::Encoding;

unsafe extern "C" {
    fn mail_deflow_v1(input: *const u16, len: usize, del_sp: bool, context: *mut c_void,
        finish: extern "C" fn(*mut c_void, *const u16, usize)) -> bool;
    fn mail_mime_decode_words_v1(input: *const u16, len: usize, context: *mut c_void,
        chars: extern "C" fn(*mut c_void, *const u16, usize, *const u8, usize, *mut c_void) -> i32,
        unusual_q: extern "C" fn(*mut c_void, *const u16, usize, *mut c_void) -> bool,
        finish: extern "C" fn(*mut c_void, *const u16, usize));
    fn mail_mime_append_chars(out: *mut c_void, text: *const u16, len: usize);
    fn mail_mime_params_v1(input: *const u16, len: usize, mode: i32, context: *mut c_void,
        supports: unsafe extern "C" fn(*mut c_void, *const u16, usize) -> bool,
        finish: unsafe extern "C" fn(*mut c_void, *const u16, usize, i32));
}

// Both backends lend their UTF-16 output only during this callback.
extern "C" fn finish_text(context: *mut c_void, data: *const u16, len: usize) {
    let units = unsafe { slice::from_raw_parts(data, len) };
    let mut output = String::new();
    let size = char::decode_utf16(units.iter().copied())
        .try_fold(0usize, |n, c| n.checked_add(c.ok()?.len_utf8()));
    if size.is_some_and(|n| output.try_reserve_exact(n).is_ok()) {
        output.extend(char::decode_utf16(units.iter().copied()).map(Result::unwrap));
        unsafe { *context.cast::<Option<String>>() = Some(output); }
    }
}

type Deflow = unsafe extern "C" fn(*const u16, usize, bool, *mut c_void,
    extern "C" fn(*mut c_void, *const u16, usize)) -> bool;

pub(crate) fn reconstruct(text: String, del_sp: bool) -> String {
    reconstruct_with(text, del_sp, mail_deflow_v1)
}

fn reconstruct_with(text: String, del_sp: bool, deflow: Deflow) -> String {
    match checked_with(&text, del_sp, deflow) {
        Some(std::borrow::Cow::Owned(result)) => result,
        _ => text, // Ordinary display stays readable even if reconstruction refused.
    }
}

/// Forward needs positive evidence; a refused reconstruction is not an unchanged body.
pub(crate) fn checked(text: &str, del_sp: bool) -> Option<std::borrow::Cow<'_, str>> {
    checked_with(text, del_sp, mail_deflow_v1)
}

fn checked_with(text: &str, del_sp: bool, deflow: Deflow) -> Option<std::borrow::Cow<'_, str>> {
    use std::borrow::Cow;
    if !text.contains('\n') && !text.starts_with([' ', '>']) && !text.ends_with([' ', '\r']) {
        return Some(Cow::Borrowed(text));
    }
    let mut input = Vec::new();
    input.try_reserve_exact(text.encode_utf16().count()).ok()?;
    input.extend(text.encode_utf16());
    let mut result: Option<String> = None;
    let ok = unsafe { deflow(input.as_ptr(), input.len(), del_sp, (&raw mut result).cast(), finish_text) };
    if ok { result.map(Cow::Owned) } else { None }
}

fn field<'a>(wire: &mut &'a [u16]) -> Option<&'a [u16]> {
    let [hi, lo, rest @ ..] = *wire else { return None };
    let (text, tail) = rest.split_at_checked((usize::from(*hi) << 16) | usize::from(*lo))?;
    *wire = tail;
    Some(text)
}

fn ascii_eq(units: &[u16], ascii: &[u8]) -> bool {
    units.len() == ascii.len() && units.iter().zip(ascii).all(|(&u, &b)|
        u8::try_from(u).is_ok_and(|a| a.eq_ignore_ascii_case(&b)))
}

#[derive(Clone, Copy)]
enum ParameterCharset { Utf16, Utf32(Utf32), Other(&'static Encoding) }

impl ParameterCharset {
    fn named(label: &[u16]) -> Option<Self> {
        let name = String::from_utf16(label).ok()?;
        if name.eq_ignore_ascii_case("utf-16") { return Some(Self::Utf16); }
        if let Some(codec) = Utf32::declared(&name) { return Some(Self::Utf32(codec)); }
        Encoding::for_label_no_replacement(name.as_bytes()).map(Self::Other)
    }

    fn decode(self, mut bytes: &[u8]) -> Option<Cow<'_, str>> {
        let enc = match self {
            Self::Utf32(codec) => return codec.text(bytes).map(Cow::Owned),
            Self::Other(enc) => enc,
            // Java's generic UTF-16 consumes a BOM and defaults to big endian.
            Self::Utf16 => match Encoding::for_bom(bytes) {
                Some((enc, skip)) if enc != encoding_rs::UTF_8 => { bytes = &bytes[skip..]; enc }
                _ => encoding_rs::UTF_16BE,
            },
        };
        Some(enc.decode_without_bom_handling(bytes).0)
    }
}

// Parameter values can contain an encoded word or adjacent words. The backend
// owns word boundaries and grouping. Only recognized desktop charsets can opt in.
fn word_matches(value: &[u16], expected: &[u8]) -> bool {
    extern "C" fn chars(_: *mut c_void, name: *const u16, len: usize, data: *const u8,
                        count: usize, out: *mut c_void) -> i32 {
        let label = unsafe { slice::from_raw_parts(name, len) };
        if data.is_null() {
            let Some(name) = header_charset(label) else { return 0 };
            if ParameterCharset::named(&name).is_none() { return 0; }
            unsafe { mail_mime_append_chars(out, name.as_ptr(), name.len()); }
        } else {
            let bytes = unsafe { slice::from_raw_parts(data, count) };
            let Some(text) = ParameterCharset::named(label).and_then(|codec| codec.decode(bytes)) else { return -1 };
            let units: Vec<_> = text.encode_utf16().collect();
            unsafe { mail_mime_append_chars(out, units.as_ptr(), units.len()); }
        }
        1
    }
    decode_words(value, chars).is_some_and(|s| s.as_bytes().eq_ignore_ascii_case(expected))
}

type WordChars = extern "C" fn(*mut c_void, *const u16, usize, *const u8, usize, *mut c_void) -> i32;

// Both callers use Android's incoming scanner and grouping through the original ABI.
fn decode_words(value: &[u16], chars: WordChars) -> Option<String> {
    // Mime4j alone owns Android's unusual quoted-printable recovery.
    extern "C" fn unusual_q(_: *mut c_void, _: *const u16, _: usize, _: *mut c_void) -> bool { false }
    let mut result = None;
    unsafe {
        mail_mime_decode_words_v1(value.as_ptr(), value.len(), (&raw mut result).cast(), chars, unusual_q, finish_text);
    }
    result
}

// Android lowercases the declared name before grouping, including its CP932 alias.
// Keep other aliases distinct when deciding whether neighboring byte runs join.
fn header_charset(name: &[u16]) -> Option<Vec<u16>> {
    let name = String::from_utf16(name).ok()?.to_ascii_lowercase();
    let name = if name == "cp932" { "shift_jis" } else { &name };
    Some(name.encode_utf16().collect())
}

fn decode_bytes<const STRICT: bool>(label: &[u16], bytes: &[u8], out: &mut Vec<u16>) -> Result<(), ()> {
    let label = String::from_utf16(label).map_err(|_| ())?;
    match label.as_str() {
        "ascii" => out.extend(bytes.iter().map(|&b| if b.is_ascii() { u16::from(b) } else { 0xfffd })),
        "latin1" => out.extend(bytes.iter().copied().map(u16::from)),
        "windows-1251" | "cp1251" | "windows-1252" | "cp1252" => {
            let enc = crate::body_decode::declared_encoding(&label).ok_or(())?;
            let codec = crate::body_decode::LegacyCharset::Windows(enc);
            out.extend(codec.header_text::<STRICT>(bytes).ok_or(())?.encode_utf16());
        }
        "euc-jp" => out.extend(crate::body_decode::strict_euc_jp(bytes).ok_or(())?.encode_utf16()),
        "iso-2022-jp" if STRICT => out.extend(crate::body_decode::strict_iso2022_jp(bytes).ok_or(())?.encode_utf16()),
        "euc-kr" if STRICT => out.extend(crate::body_decode::strict_euc_kr(bytes).ok_or(())?.encode_utf16()),
        "utf-16" | "utf-16le" | "utf-16be" => {
            // Like CharsetSupport.decodeWordBytes, show a single replacement for
            // a dangling byte after valid code units. Do not relax body decoding.
            let even = bytes.len() & !1;
            if STRICT && even != bytes.len() { return Err(()); }
            out.extend(crate::body_decode::strict_utf16(&label, &bytes[..even]).ok_or(())?.encode_utf16());
            if even != bytes.len() { out.push(0xfffd); }
        }
        // Avoid accepting WHATWG aliases such as ISO-8859-9 -> Windows-1254.
        // These explicit compatibility codecs are used by the desktop MIME reader.
        other => {
            if let Some(codec) = crate::body_decode::Utf32::declared(other) {
                out.extend(codec.text(bytes).ok_or(())?.encode_utf16());
                return Ok(());
            }
            let enc = match other {
                "utf-8" | "utf8" | "koi8-r" |
                "shift_jis" | "big5" | "gbk" | "euc-kr" | "iso-2022-jp" =>
                    crate::body_decode::declared_encoding(other),
                _ => {
                    let legacy = crate::body_decode::legacy_display_encoding(other).ok_or(())?;
                    out.extend(legacy.header_text::<STRICT>(bytes).ok_or(())?.encode_utf16());
                    return Ok(());
                }
            }.ok_or(())?;
            out.extend(enc.decode_without_bom_handling_and_without_replacement(bytes).ok_or(())?.encode_utf16());
        }
    }
    Ok(())
}

pub(crate) fn decode_header_value(value: &str) -> Option<String> {
    header_words::<false>(value)
}

/// The import path has already validated the encoded words' transfer syntax.
/// Do not repair a dangling UTF-16 octet for a subject that can seed a draft.
pub(crate) fn decode_import_words(value: &str) -> Option<String> {
    header_words::<true>(value)
}

fn header_words<const STRICT: bool>(value: &str) -> Option<String> {
    extern "C" fn chars<const STRICT: bool>(_: *mut c_void, name: *const u16, len: usize, data: *const u8,
                        count: usize, out: *mut c_void) -> i32 {
        let label = unsafe { slice::from_raw_parts(name, len) };
        let units = if data.is_null() {
            let Some(name) = header_charset(label) else { return -1 };
            name
        } else {
            let mut units = Vec::new();
            if decode_bytes::<STRICT>(label, unsafe { slice::from_raw_parts(data, count) }, &mut units).is_err() { return -1; }
            units
        };
        unsafe { mail_mime_append_chars(out, units.as_ptr(), units.len()); }
        1
    }
    let units: Vec<_> = value.encode_utf16().collect();
    decode_words(&units, chars::<STRICT>)
}

fn flags(mut wire: &[u16]) -> Option<bool> {
    if !ascii_eq(field(&mut wire)?, b"text/plain") { return None; }
    let (mut flowed, mut del_sp) = (false, false);
    // The DECODE records have the same layout as Android's MimeParameterDecoder.
    while let Some((&tag, tail)) = wire.split_first() {
        wire = tail;
        if tag == 8 { break; } // Earlier, successfully parsed parameters remain usable.
        let name = field(&mut wire)?;
        let value = field(&mut wire)?;
        let (target, expected): (Option<&mut bool>, &[u8]) = if ascii_eq(name, b"format") {
            (Some(&mut flowed), b"flowed")
        } else if ascii_eq(name, b"delsp") {
            (Some(&mut del_sp), b"yes")
        } else { (None, b"") };
        match tag {
            1 | 2 => if let Some(target) = target {
                *target = if tag == 2 && value.windows(2).any(|w| w == [61, 63]) {
                    word_matches(value, expected)
                } else { ascii_eq(value, expected) };
            },
            3 => (), // Duplicate or superseded parameter.
            4 => {
                let mut decoded = String::new();
                let mut codec = target.as_ref().and_then(|_| ParameterCharset::named(value));
                loop {
                    let (&part, tail) = wire.split_first()?;
                    wire = tail;
                    if part == 7 { break; }
                    let chunk = field(&mut wire)?;
                    let Some(encoding) = codec else { continue };
                    match part {
                        5 => {
                            let bytes: Vec<u8> = chunk.iter().map(|&u| u as u8).collect();
                            if let Some(text) = encoding.decode(&bytes) { decoded.push_str(&text); }
                            else { codec = None; } // A bad delsp does not undo a valid format.
                        }
                        6 => decoded.push_str(&String::from_utf16(chunk).ok()?),
                        _ => return None,
                    }
                }
                if let Some(target) = target { *target = codec.is_some() && decoded.as_bytes().eq_ignore_ascii_case(expected); }
            }
            _ => return None,
        }
    }
    flowed.then_some(del_sp)
}

pub(crate) fn del_sp(content_type: &str) -> Option<bool> {
    if !content_type.as_bytes().windows(6).any(|s| s.eq_ignore_ascii_case(b"format")) { return None; }
    // Request encoded records even for labels the desktop does not support.
    // Treating undecoded bytes as literal ASCII could incorrectly enable flowed text.
    unsafe extern "C" fn encoded_record(_: *mut c_void, _: *const u16, _: usize) -> bool { true }
    unsafe extern "C" fn finish(context: *mut c_void, data: *const u16, len: usize, error: i32) {
        if error == -1 {
            unsafe { *context.cast::<Option<bool>>() = flags(slice::from_raw_parts(data, len)); }
        }
    }
    let input: Vec<_> = content_type.encode_utf16().collect();
    let mut result: Option<bool> = None;
    // Both pointers remain valid until the synchronous backend call returns.
    unsafe { mail_mime_params_v1(input.as_ptr(), input.len(), 2, (&raw mut result).cast(), encoded_record, finish); }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn refused_reconstruction_is_distinct_from_proved_unchanged_text() {
        unsafe extern "C" fn refuse(_: *const u16, _: usize, _: bool, _: *mut c_void,
                                    _: extern "C" fn(*mut c_void, *const u16, usize)) -> bool { false }
        let original = String::from("  indented \r\ntext");
        assert!(checked_with(&original, true, refuse).is_none());
        let buffer = original.as_ptr();
        let result = reconstruct_with(original, true, refuse);
        assert_eq!(result, "  indented \r\ntext");
        assert_eq!(result.as_ptr(), buffer);
        assert!(matches!(checked_with("plain", true, refuse), Some(std::borrow::Cow::Borrowed("plain"))));
    }
}
