//! MIME display replacement is separate from strict source admission.
use alloc::{borrow::Cow, format, string::String};
use encoding_rs::{UTF_8, WINDOWS_1252};
use super::Headers;
#[path = "charset_core.rs"] mod core_impl;
use crate::mail_jis as jis;
use crate::mail_iso2022 as iso2022;
use crate::mail_charset_policy::{alias, variant_stem, ISO_SUFFIX, SHIFT_SUFFIX};
#[path = "charset_unicode.rs"] mod unicode;
pub use core_impl::*;
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CharsetError { MalformedJis }

/// CharsetSupport policy: absent/zero/unknown defaults to ASCII replacement.
/// No global BOM sniff; caller owns transfer decoding and HTML charset hints.
pub fn decode_message(bytes: &[u8], label: Option<&str>, message: Option<&Headers>) -> Result<String, CharsetError> {
    decode_message_with(bytes, label, message, |_, _| None)
}
/// A pure adapter may supply platform/carrier codecs before native fallback.
pub fn decode_message_with(bytes: &[u8], label: Option<&str>, message: Option<&Headers>,
    mut codec: impl FnMut(&str, &[u8]) -> Option<String>,
) -> Result<String, CharsetError> {
    let mut label = label.unwrap_or("us-ascii").to_ascii_lowercase();
    if let Some(canonical) = alias(Some(label.as_bytes())) { label = String::from(canonical); }
    if matches!(label.as_str(), "shift_jis" | "iso-2022-jp") {
        if let Some(variant) = message.and_then(jis::variant) { label = format!("x-{}-{}-2007", variant.name(), label); }
    }
    if let Some(text) = codec(&label, bytes) { return Ok(text); }
    let mut input = Cow::Borrowed(bytes);
    if variant_stem(label.as_bytes(), ISO_SUFFIX).is_some() {
        input = Cow::Owned(iso2022::to_shift_jis(bytes).ok_or(CharsetError::MalformedJis)?);
        label = format!("x-{}-shift_jis-2007", &label[2..label.len() - ISO_SUFFIX.len()]);
        if let Some(text) = codec(&label, &input) { return Ok(text); }
    }
    let variant = variant_stem(label.as_bytes(), SHIFT_SUFFIX);
    let iphone = variant == Some(&b"iphone"[..]);
    if variant.is_some() {
        label = String::from("shift_jis");
        if let Some(text) = codec(&label, &input) { return Ok(if iphone { jis::import_iphone(&text) } else { text }); }
    }
    if label.strip_prefix("iso-2022-jp-").is_some_and(|tail| !tail.is_empty() && tail.bytes().all(|b| b.is_ascii_digit())) {
        label = String::from("iso-2022-jp");
        if let Some(text) = codec(&label, &input) { return Ok(text); }
    }
    let text = decode_native(&input, &label);
    Ok(if iphone { jis::import_iphone(&text) } else { text })
}
fn ascii(bytes: &[u8]) -> String { bytes.iter().map(|&b| if b.is_ascii() { char::from(b) } else { '\u{fffd}' }).collect() }
fn latin1(label: &str) -> bool {
    ["iso-8859-1", "iso8859-1", "iso8859_1", "iso_8859-1", "iso_8859-1:1987", "latin1", "latin-1", "l1", "ibm819", "cp819", "csisolatin1"].contains(&label)
}
fn legal_label(label: &str) -> bool {
    label.as_bytes().first().is_some_and(u8::is_ascii_alphanumeric)
        && label.bytes().all(|b| b.is_ascii_alphanumeric() || b"-+.:_".contains(&b))
}
fn decode_native(bytes: &[u8], label: &str) -> String {
    // Encoding::for_label trims whitespace; Java Charset.isSupported does not.
    if !legal_label(label) { return ascii(bytes); }
    if matches!(label, "us-ascii" | "ascii" | "iso646-us" | "iso_646.irv:1991" | "ansi_x3.4-1968" | "cp367" | "ibm367" | "csascii") { return ascii(bytes); }
    if latin1(label) { return bytes.iter().copied().map(char::from).collect(); }
    if matches!(label, "utf-32" | "utf-32be" | "utf-32le") { return unicode::utf32(bytes, label); }
    if matches!(label, "utf-16" | "utf-16be" | "utf-16le") { return unicode::utf16(bytes, label); }
    if ["euc-kr", "euc_kr", "ks_c_5601-1987", "ksc5601", "cseuckr"].contains(&label) { return euc_kr(bytes); }
    let encoding = if matches!(label, "windows-949" | "ms949" | "cp949") { Some(encoding_rs::EUC_KR) } else { declared_body_encoding(label) };
    let Some(enc) = encoding.filter(|enc| *enc != encoding_rs::X_USER_DEFINED) else { return ascii(bytes); };
    if enc == UTF_8 { return String::from_utf8_lossy(bytes).into_owned(); }
    if enc == encoding_rs::UTF_16LE || enc == encoding_rs::UTF_16BE { return unicode::utf16(bytes, if enc == encoding_rs::UTF_16LE { "utf-16le" } else { "utf-16be" }); }
    if enc == encoding_rs::WINDOWS_1251 || enc == WINDOWS_1252 { return core_impl::windows_text(enc, bytes).into_owned(); }
    let legacy = core_impl::classify_legacy(label, enc);
    if let Some(LegacyCharset::Windows(enc)) = legacy { return core_impl::windows_text(enc, bytes).into_owned(); }
    let text = enc.decode_without_bom_handling(bytes).0;
    if matches!(legacy, Some(LegacyCharset::Latin5)) { core_impl::correct_single_byte(bytes, text, false).into_owned() }
    else if enc == encoding_rs::KOI8_U { core_impl::correct_single_byte(bytes, text, true).into_owned() }
    else { text.into_owned() }
}
// WHATWG EUC-KR also accepts Windows-949. Keep MIME EUC-KR separate.
fn euc_kr(mut bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len());
    while let Some((&lead, rest)) = bytes.split_first() {
        if lead.is_ascii() { out.push(char::from(lead)); bytes = rest; continue; }
        if (0xa1..=0xfe).contains(&lead) && rest.first().is_some_and(|b| (0xa1..=0xfe).contains(b)) {
            match encoding_rs::EUC_KR.decode_without_bom_handling_and_without_replacement(&bytes[..2]) { Some(text) => out.push_str(&text), None => out.push('\u{fffd}') }
            bytes = &bytes[2..];
        } else { out.push('\u{fffd}'); bytes = rest; }
    }
    out
}

/// Strict encoded-word adapter. Unknown or undecodable octets retain their
/// wire spelling; body replacement policy must not manufacture header text.
pub fn decode_supported_word(bytes: &[u8], label: &str, message: Option<&Headers>) -> Option<String> {
    let lower = label.to_ascii_lowercase();
    if !legal_label(&lower) { return None; }
    if matches!(lower.as_str(), "0" | "us-ascii" | "ascii" | "iso646-us" | "iso_646.irv:1991" | "ansi_x3.4-1968" | "cp367" | "ibm367" | "csascii") {
        return bytes.is_ascii().then(|| ascii(bytes));
    }
    if latin1(&lower) { return Some(bytes.iter().copied().map(char::from).collect()); }
    if let Some(codec) = Utf32::declared(&lower) { return codec.text(bytes); }
    if matches!(lower.as_str(), "utf-16" | "utf-16le" | "utf-16be") { return strict_utf16(&lower, bytes).map(Cow::into_owned); }
    if matches!(lower.as_str(), "euc-kr" | "euc_kr" | "ks_c_5601-1987" | "ksc5601" | "cseuckr") { return strict_euc_kr(bytes).map(Cow::into_owned); }
    if let Some(legacy) = legacy_display_encoding(&lower) { return legacy.decode(bytes).map(Cow::into_owned); }
    let enc = if matches!(lower.as_str(), "windows-949" | "ms949" | "cp949") { encoding_rs::EUC_KR } else { declared_body_encoding(&lower)? };
    if enc == encoding_rs::X_USER_DEFINED { return None; }
    if enc == encoding_rs::EUC_JP { return strict_euc_jp(bytes).map(Cow::into_owned); }
    if enc == encoding_rs::ISO_2022_JP { strict_iso2022_jp(bytes)?; }
    let text = enc.decode_without_bom_handling_and_without_replacement(bytes)?;
    if (enc == WINDOWS_1252 || enc == encoding_rs::WINDOWS_1251) && text.chars().any(|c| matches!(c, '\u{80}'..='\u{9f}')) { return None; }
    if matches!(lower.as_str(), "shift_jis" | "cp932" | "iso-2022-jp") { decode_message(bytes, Some(label), message).ok() }
    else { Some(text.into_owned()) }
}
