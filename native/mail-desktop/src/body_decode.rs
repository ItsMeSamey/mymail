//! Decode a stored MIME body before passing its text to the reader.
//! The caller bounds the selected part; no file or network access happens here.
use encoding_rs::{Encoding, UTF_8, WINDOWS_1252};
use std::borrow::Cow;

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum DecodeError {
    TransferEncoding,
    InvalidBase64,
    Charset,
}

impl std::fmt::Display for DecodeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::TransferEncoding => "Unsupported message transfer encoding.",
            Self::InvalidBase64 => "Incomplete or invalid Base64 message body.",
            Self::Charset => "Unsupported message character encoding.",
        })
    }
}

#[cfg(test)]
fn decode(encoding: &str, charset: &str, bytes: &[u8]) -> Result<String, DecodeError> {
    decode_input(encoding, charset, false, Cow::Borrowed(bytes))
}

pub fn decode_owned(encoding: &str, charset: &str, html: bool, bytes: Vec<u8>) -> Result<String, DecodeError> {
    decode_input(encoding, charset, html, Cow::Owned(bytes))
}

/// Explicit MIME UTF-32. Do not guess it from NUL bytes or a UTF-16LE BOM prefix.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Utf32 { Auto, Big, Little }

impl Utf32 {
    pub(crate) fn declared(label: &str) -> Option<Self> {
        if label.eq_ignore_ascii_case("utf-32") { Some(Self::Auto) }
        else if label.eq_ignore_ascii_case("utf-32be") { Some(Self::Big) }
        else if label.eq_ignore_ascii_case("utf-32le") { Some(Self::Little) }
        else { None }
    }

    pub(crate) fn text(self, bytes: &[u8]) -> Option<String> {
        let (words, rest) = bytes.as_chunks::<4>();
        if !rest.is_empty() { return None; }
        let mark = words.first().and_then(|first| match u32::from_be_bytes(*first) {
            0xfeff => Some(Self::Big), 0xfffe0000 => Some(Self::Little), _ => None,
        });
        // Java and ICU differ on whether a matching explicit-endian BOM is
        // text. Only the generic label unambiguously consumes an initial mark.
        if self != Self::Auto && mark.is_some() { return None; }
        let little = mark.unwrap_or(self) == Self::Little;
        let words = if mark.is_some() { &words[1..] } else { words };
        let mut text = String::with_capacity(words.len());
        for &word in words {
            text.push(char::from_u32(if little { u32::from_le_bytes(word) } else { u32::from_be_bytes(word) })?);
        }
        Some(text)
    }
}

// MIME labels recognized by Mail but missing from the Web label table.
pub(crate) fn declared_encoding(label: &str) -> Option<&'static Encoding> {
    if label.eq_ignore_ascii_case("cp932") { Some(encoding_rs::SHIFT_JIS) }
    else if label.eq_ignore_ascii_case("latin9") { Some(encoding_rs::ISO_8859_15) }
    else { Encoding::for_label_no_replacement(label.as_bytes()) }
}

// Keep the MIME identity where the Web table is shared: Latin-5 and
// Windows-1254 disagree on C1 octets and cannot corroborate one another.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum LegacyCharset { Latin5, Table(&'static Encoding), Windows(&'static Encoding) }

pub(crate) fn legacy_display_encoding(label: &str) -> Option<LegacyCharset> {
    classify_legacy(label, declared_encoding(label)?)
}

fn classify_legacy(label: &str, enc: &'static Encoding) -> Option<LegacyCharset> {
    if enc == encoding_rs::WINDOWS_1254
        && ["iso-8859-9", "latin5", "l5"].iter().any(|s| label.eq_ignore_ascii_case(s)) {
        return Some(LegacyCharset::Latin5);
    }
    // The OEM 866 labels share Mail's byte table. CP125x names identify the
    // corresponding Windows table; CP874 is a distinct IBM codec in Mail.
    let name = enc.name();
    let latin = |n: char| label.strip_suffix(n)
        .is_some_and(|p| p.eq_ignore_ascii_case("l") || p.eq_ignore_ascii_case("latin"));
    let exact_alias = match name {
        "ISO-8859-2" => latin('2'),
        "ISO-8859-3" => latin('3'),
        "ISO-8859-4" => latin('4'),
        "ISO-8859-10" => latin('6'),
        "ISO-8859-15" => latin('9'),
        "ISO-8859-5" => label.eq_ignore_ascii_case("cyrillic"),
        "ISO-8859-6" => label.eq_ignore_ascii_case("arabic"),
        "ISO-8859-7" => label.eq_ignore_ascii_case("greek") || label.eq_ignore_ascii_case("greek8"),
        "ISO-8859-8" => label.eq_ignore_ascii_case("hebrew"),
        "IBM866" => ["866", "cp866", "csibm866"].iter().any(|s| label.eq_ignore_ascii_case(s)),
        _ => name.strip_prefix("windows-125").and_then(|digit| label.strip_suffix(digit))
            .is_some_and(|prefix| prefix.eq_ignore_ascii_case("cp125")),
    };
    if !exact_alias && !label.eq_ignore_ascii_case(name) { return None; }
    Some(match name {
        "ISO-8859-2" | "ISO-8859-3" | "ISO-8859-4" | "ISO-8859-5" | "ISO-8859-6" |
        "ISO-8859-7" | "ISO-8859-8" | "ISO-8859-10" | "ISO-8859-13" | "ISO-8859-14" |
        "IBM866" | "ISO-8859-15" | "KOI8-U" | "windows-1256" | "macintosh" => LegacyCharset::Table(enc),
        "windows-874" | "windows-1250" | "windows-1253" | "windows-1254" | "windows-1255" |
        "windows-1257" | "windows-1258" => LegacyCharset::Windows(enc),
        _ => return None,
    })
}

// On these Windows code pages, the Web table can assign characters to bytes
// Mail's platform codec leaves undefined (including 0xCA in Windows-1255).
fn windows_undefined(enc: &'static Encoding, c: char) -> bool {
    matches!(c, '\u{80}'..='\u{9f}') || (enc == encoding_rs::WINDOWS_1255 && c == '\u{05ba}')
}

fn windows_text<'a>(enc: &'static Encoding, bytes: &'a [u8]) -> Cow<'a, str> {
    let (text, _) = enc.decode_without_bom_handling(bytes);
    let unmapped = |c| windows_undefined(enc, c);
    if text.contains(unmapped) { Cow::Owned(text.replace(unmapped, "�")) } else { text }
}

/// The caller has selected a single-byte MIME charset, not a Windows alias.
/// Its Web table emits one BMP scalar per original byte.
fn correct_single_byte<'a>(bytes: &[u8], text: Cow<'a, str>, koi8_u: bool) -> Cow<'a, str> {
    if bytes.is_ascii() { return text; }
    Cow::Owned(bytes.iter().zip(text.chars()).map(|(&b, web)| match (koi8_u, b) {
        (true, 0xae) => '╝', (true, 0xbe) => '╬',
        (false, 0x80..=0x9f) => char::from(b), // ISO Latin-1 and Latin-5 preserve C1
        _ => web,
    }).collect())
}

impl LegacyCharset {
    pub(crate) fn header_text<const STRICT: bool>(self, bytes: &[u8]) -> Option<Cow<'_, str>> {
        if !STRICT {
            if let Self::Windows(enc) = self { return Some(windows_text(enc, bytes)); }
        }
        self.decode(bytes)
    }

    /// Strict import/Forward must never turn an undefined octet into authored text.
    pub(crate) fn decode(self, bytes: &[u8]) -> Option<Cow<'_, str>> {
        let enc = match self {
            Self::Latin5 => encoding_rs::WINDOWS_1254,
            Self::Table(enc) | Self::Windows(enc) => enc,
        };
        let text = enc.decode_without_bom_handling_and_without_replacement(bytes)?;
        Some(match self {
            Self::Latin5 => correct_single_byte(bytes, text, false),
            Self::Table(enc) if enc == encoding_rs::KOI8_U => correct_single_byte(bytes, text, true),
            Self::Windows(_) if text.chars().any(|c| windows_undefined(enc, c)) => return None,
            _ => text,
        })
    }
}

// The Web EUC-KR decoder also accepts Windows-949 extensions. Those bytes
// can display as Hangul here but replacement characters in Mail. Admit only
// ASCII and assigned two-byte KS X 1001 characters on strict Mail paths.
pub(crate) fn strict_euc_kr(bytes: &[u8]) -> Option<Cow<'_, str>> {
    let mut units = bytes.iter().copied();
    while let Some(lead) = units.next() {
        if !lead.is_ascii() && (!(0xa1..=0xfe).contains(&lead) || !(0xa1..=0xfe).contains(&units.next()?)) {
            return None;
        }
    }
    encoding_rs::EUC_KR.decode_without_bom_handling_and_without_replacement(bytes)
}

// JIS X 0208 in its 7-bit row/cell representation. The Web table assigns
// additional vendor cells and disagrees with Mail on seven punctuation cells.
fn common_jis0208(row: u8, cell: u8) -> bool {
    (0x21..=0x74).contains(&row) && row != 0x2d && (0x21..=0x7e).contains(&cell)
        && !matches!((row, cell), (0x21, 0x3d | 0x41 | 0x42 | 0x5d | 0x71 | 0x72) | (0x22, 0x4c))
}

/// Decode the EUC-JP repertoire shared by Mail's Java/ICU codecs and the
/// Web decoder. Do not turn a vendor symbol or an ambiguous punctuation
/// code into new authored text during import or Forward.
pub(crate) fn strict_euc_jp(bytes: &[u8]) -> Option<Cow<'_, str>> {
    let mut units = bytes.iter().copied();
    while let Some(lead) = units.next() {
        match lead {
            0..=0x7f => (),
            0x8e if (0xa1..=0xdf).contains(&units.next()?) => (),
            0x8f if (0xa1..=0xfe).contains(&units.next()?) && (0xa1..=0xfe).contains(&units.next()?) => (),
            0xa1..=0xf4 if common_jis0208(lead - 0x80, units.next()?.checked_sub(0x80)?) => (),
            _ => return None,
        }
    }
    encoding_rs::EUC_JP.decode_without_bom_handling_and_without_replacement(bytes)
}

/// Only self-contained ASCII, JIS Roman and JIS X 0208-1983 runs can
/// supply authored text. A tolerant display of the same bytes is not proof.
pub(crate) fn strict_iso2022_jp(bytes: &[u8]) -> Option<Cow<'_, str>> {
    enum Set { Ascii, Roman, Double }
    let mut set = Set::Ascii;
    let mut units = bytes.iter().copied();
    while let Some(b) = units.next() {
        match b {
            0x1b => set = match (units.next()?, units.next()?) {
                (b'(', b'B') => Set::Ascii,
                (b'(', b'J') => Set::Roman,
                (b'$', b'B') => Set::Double,
                _ => return None,
            },
            _ if matches!(set, Set::Double) => {
                if !common_jis0208(b, units.next()?) { return None; }
            }
            b'\r' | b'\n' if !matches!(set, Set::Ascii) => return None,
            _ => (), // The strict codec also rejects high bytes, SO/SI and empty shifts.
        }
    }
    if !matches!(set, Set::Ascii) { return None; }
    encoding_rs::ISO_2022_JP.decode_without_bom_handling_and_without_replacement(bytes)
}

/// Generic Java UTF-16 consumes its BOM and defaults to BE. Explicit endian
/// labels retain a matching BOM as text; contradicting BOMs remain unsupported.
pub(crate) fn strict_utf16<'a>(label: &str, bytes: &'a [u8]) -> Option<Cow<'a, str>> {
    let endian = match label {
        "utf-16" | "utf-16be" => encoding_rs::UTF_16BE,
        "utf-16le" => encoding_rs::UTF_16LE,
        _ => return None,
    };
    let (encoding, bytes) = match Encoding::for_bom(bytes).filter(|(encoding, _)| *encoding != UTF_8) {
        Some((bom, n)) if label == "utf-16" => (bom, &bytes[n..]),
        Some((bom, _)) if bom != endian => return None,
        _ => (endian, bytes),
    };
    encoding.decode_without_bom_handling_and_without_replacement(bytes)
}

pub(crate) fn declared_body_encoding(label: &str) -> Option<&'static Encoding> {
    // The stored reader has already consumed any BOM. Mail's generic MIME
    // UTF-16 defaults to big endian here; the Web label defaults to little endian.
    if label.eq_ignore_ascii_case("utf-16") { return Some(encoding_rs::UTF_16BE); }
    declared_encoding(label).or_else(|| {
        // Android falls back to base ISO-2022-JP for unsupported numbered labels.
        const PREFIX: &[u8] = b"iso-2022-jp-";
        let (prefix, digits) = label.as_bytes().split_at_checked(PREFIX.len())?;
        (prefix.eq_ignore_ascii_case(PREFIX)
            && !digits.is_empty()
            && digits.iter().all(u8::is_ascii_digit))
            .then_some(encoding_rs::ISO_2022_JP)
    })
}

// These display codecs are already supported for explicitly labelled MIME
// bodies and read-only words. This is not an author/draft admission rule.
pub(crate) fn is_mail_display_codec(enc: &'static Encoding) -> bool {
    [encoding_rs::SHIFT_JIS, encoding_rs::WINDOWS_1251, encoding_rs::KOI8_R,
        encoding_rs::BIG5, encoding_rs::GBK, encoding_rs::EUC_KR, encoding_rs::ISO_2022_JP]
        .contains(&enc)
}

fn supported_html_hint(label: &str) -> bool {
    // Match the original Mail decoder's aliases, not all WHATWG labels.
    if ["iso-8859-1", "latin1", "utf8", "cp1252", "cp1251", "cp932",
        "windows-31j", "ms932", "sjis", "koi8_r"].iter().any(|s| label.eq_ignore_ascii_case(s)) {
        return true;
    }
    legacy_display_encoding(label).is_some() || declared_encoding(label).is_some_and(|enc|
        label.eq_ignore_ascii_case(enc.name())
            && (enc == UTF_8 || enc == WINDOWS_1252 || is_mail_display_codec(enc)))
}

// MessageExtractor checks this particular legacy declaration in the first 256
// transfer-decoded bytes of HTML without a MIME charset. Not an HTML5 sniff:
// other attributes, shorthand meta tags and the rest of the document are not input.
pub(crate) fn html_charset(bytes: &[u8]) -> Option<&str> {
    fn after<'a>(s: &'a [u8], token: &[u8]) -> Option<&'a [u8]> {
        let (prefix, rest) = s.split_at_checked(token.len())?;
        prefix.eq_ignore_ascii_case(token).then_some(rest)
    }
    let mut head = &bytes[..bytes.len().min(256)];
    while let Some(i) = head.iter().position(|&b| b == b'<') {
        head = &head[i + 1..];
        let Some(rest) = after(head, b"meta http-equiv=") else { continue };
        let rest = rest.strip_prefix(b"\"").unwrap_or(rest);
        let Some(rest) = after(rest, b"content-type") else { continue };
        let rest = rest.strip_prefix(b"\"").unwrap_or(rest);
        let Some(rest) = after(rest, b" content=\"text/html; charset=") else { continue };
        let line = rest.split(|b| matches!(*b, b'\r' | b'\n')).next()?;
        // The Java capture is nonempty, even when the first two bytes are a terminator.
        let Some(end) = line.get(1..).and_then(|s| s.windows(2).position(|w| w == b"\">"))
            else { continue };
        let label = std::str::from_utf8(&line[..=end]).ok()?;
        // An unsupported hint does not invalidate a previously readable part.
        return supported_html_hint(label).then_some(label);
    }
    None
}

fn decode_input(
    encoding: &str,
    charset: &str,
    html: bool,
    bytes: Cow<'_, [u8]>,
) -> Result<String, DecodeError> {
    let body = transfer(encoding, bytes)?;
    let declared = charset.trim().trim_matches('"');
    if let Some(codec) = Utf32::declared(declared) {
        return codec.text(&body).ok_or(DecodeError::Charset);
    }
    if let Some((enc, n)) = Encoding::for_bom(&body) {
        return Ok(enc.decode_without_bom_handling(&body[n..]).0.into_owned());
    }
    let label = if html && charset.is_empty() { html_charset(&body).unwrap_or("") }
        else { declared };
    let assume = label.is_empty() || label == "0" || label.eq_ignore_ascii_case("us-ascii")
        || label.eq_ignore_ascii_case("ascii");
    let enc = if assume { None } else { declared_body_encoding(label) };
    if let Some(enc) = enc.filter(|&e| e != UTF_8) {
        let legacy = classify_legacy(label, enc);
        if let Some(LegacyCharset::Windows(codec)) = legacy {
            return Ok(windows_text(codec, &body).into_owned());
        }
        // Web aliases for Latin-1 share the Windows-1252 table but have real C1 characters.
        if enc == encoding_rs::WINDOWS_1251 || (enc == WINDOWS_1252 &&
            (label.eq_ignore_ascii_case("windows-1252") || label.eq_ignore_ascii_case("cp1252"))) {
            return Ok(windows_text(enc, &body).into_owned());
        }
        let (text, _) = enc.decode_without_bom_handling(&body);
        let koi8_u = label.eq_ignore_ascii_case("koi8-u");
        let latin = matches!(legacy, Some(LegacyCharset::Latin5))
            || label.eq_ignore_ascii_case("iso-8859-1") || label.eq_ignore_ascii_case("latin1");
        return Ok(if latin || koi8_u { correct_single_byte(&body, text, koi8_u) } else { text }.into_owned());
    }
    // UTF-8 or unlabeled UTF-8: reuse the transfer buffer, if there is one.
    // Unknown MIME labels are recoverable when the bytes are already valid UTF-8.
    let bad_utf8 = match body {
        Cow::Borrowed(b) => match std::str::from_utf8(b) {
            Ok(text) => return Ok(text.to_owned()),
            Err(_) => Cow::Borrowed(b),
        },
        Cow::Owned(b) => match String::from_utf8(b) {
            Ok(text) => return Ok(text),
            Err(e) => Cow::Owned(e.into_bytes()),
        },
    };
    let fallback = if assume { WINDOWS_1252 } else { enc.ok_or(DecodeError::Charset)? };
    Ok(fallback.decode_without_bom_handling(&bad_utf8).0.into_owned())
}

pub(crate) fn transfer<'a>(encoding: &str, bytes: Cow<'a, [u8]>) -> Result<Cow<'a, [u8]>, DecodeError> {
    let encoding = encoding.trim();
    Ok(if encoding.is_empty()
        || ["7bit", "8bit", "binary"].iter().any(|s| encoding.eq_ignore_ascii_case(s))
    {
        bytes
    } else if encoding.eq_ignore_ascii_case("quoted-printable") {
        let decoded = quoted_printable(&bytes, QuotedMode::StoredBody)
            .expect("stored bodies accept malformed escapes");
        match decoded {
            Cow::Borrowed(_) => bytes,
            Cow::Owned(decoded) => Cow::Owned(decoded),
        }
    } else if encoding.eq_ignore_ascii_case("base64") {
        Cow::Owned(base64(&bytes, Base64Padding::Optional)?)
    } else {
        return Err(DecodeError::TransferEncoding);
    })
}

fn hex(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'A'..=b'F' | b'a'..=b'f' => Some((byte | 32) - b'a' + 10),
        _ => None,
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum QuotedMode {
    StoredBody,
    WireBody,
    HeaderWord,
}

pub(crate) fn quoted_printable(bytes: &[u8], mode: QuotedMode) -> Option<Cow<'_, [u8]>> {
    let mut out = None;
    let mut offset = 0;
    for line in bytes.split_inclusive(|&b| b == b'\n') {
        let before_lf = line.strip_suffix(b"\n");
        let raw = match before_lf {
            Some(l) => l.strip_suffix(b"\r").unwrap_or(l),
            None => line,
        };
        // The cached reader drops transport padding before testing for a soft
        // break. Import preserves physical whitespace and rejects bad escapes.
        let text = if mode == QuotedMode::StoredBody {
            let end = raw.iter().rposition(|b| !matches!(b, b' ' | b'\t')).map_or(0, |i| i + 1);
            &raw[..end]
        } else {
            raw
        };
        let first = text.iter()
            .position(|&b| b == b'=' || (mode == QuotedMode::HeaderWord && b == b'_'));
        if text.len() == raw.len() && first.is_none() {
            if let Some(buffer) = out.as_mut() {
                Vec::extend_from_slice(buffer, line);
            }
        } else {
            let buffer = out.get_or_insert_with(|| {
                let mut vec = Vec::with_capacity(bytes.len());
                vec.extend_from_slice(&bytes[..offset]);
                vec
            });
            let soft = mode != QuotedMode::HeaderWord && before_lf.is_some() && text.ends_with(b"=");
            let text = if soft { &text[..text.len() - 1] } else { text };
            let first = first.unwrap_or(text.len()).min(text.len());
            buffer.extend_from_slice(&text[..first]);
            let mut tail = &text[first..];
            while let Some((&b, next)) = tail.split_first() {
                if b == b'=' {
                    if let [high, low, rest @ ..] = next {
                        if let (Some(high), Some(low)) = (hex(*high), hex(*low)) {
                            buffer.push(high << 4 | low);
                            tail = rest;
                            continue;
                        }
                    }
                    if mode != QuotedMode::StoredBody {
                        return None;
                    }
                }
                buffer.push(if mode == QuotedMode::HeaderWord && b == b'_' { b' ' } else { b });
                tail = next;
            }
            if !soft {
                buffer.extend_from_slice(&line[raw.len()..]);
            }
        }
        offset += line.len();
    }
    Some(out.map_or(Cow::Borrowed(bytes), Cow::Owned))
}

pub(crate) enum Base64Padding { Required, Optional }

pub(crate) fn base64(bytes: &[u8], padding: Base64Padding) -> Result<Vec<u8>, DecodeError> {
    let mut out = Vec::with_capacity(bytes.len() - bytes.len().div_ceil(4));
    let (mut bits, mut count, mut pads) = (0u16, 0u8, 0u8);
    for &b in bytes {
        let value = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b' ' | b'\t' | b'\r' | b'\n' => continue,
            b'=' if pads < 2 => { pads += 1; continue; }
            _ => return Err(DecodeError::InvalidBase64),
        };
        if pads != 0 { return Err(DecodeError::InvalidBase64); }
        bits = (bits << 6) | u16::from(value);
        count += 6;
        if count >= 8 {
            count -= 8;
            out.push((bits >> count) as u8);
        }
    }
    // Stored bodies may omit padding. Any supplied padding must finish the final quartet.
    if count == 6 || ((pads != 0 || matches!(padding, Base64Padding::Required)) && pads * 2 != count) {
        return Err(DecodeError::InvalidBase64);
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn declared_utf32_only_admits_complete_scalars_in_the_selected_order() {
        let scalars = ['A', '界', '💙', '\u{feff}', '\u{10ffff}'];
        let expected: String = scalars.iter().collect();
        for (le, tag, mark) in [(true, "UTF-32LE", [0xff,0xfe,0,0]), (false, "utf-32be", [0,0,0xfe,0xff])] {
            let bytes: Vec<_> = scalars.iter().flat_map(|&c|
                if le { (c as u32).to_le_bytes() } else { (c as u32).to_be_bytes() }).collect();
            assert_eq!(decode("binary", tag, &bytes).unwrap(), expected);
            if !le { assert_eq!(decode("binary", "utf-32", &bytes).unwrap(), expected); }
            let marked = [&mark[..], &bytes].concat();
            assert_eq!(decode("binary", "Utf-32", &marked).unwrap(), expected);
            assert_eq!(decode("binary", tag, &marked), Err(DecodeError::Charset));
            for len in 1..4 {
                assert_eq!(decode("binary", tag, &bytes[..bytes.len()-len]), Err(DecodeError::Charset));
            }
        }
        for invalid in [0xd800u32, 0xdfff, 0x110000, u32::MAX] {
            assert_eq!(decode("8bit", "utf-32", &invalid.to_be_bytes()), Err(DecodeError::Charset));
            assert_eq!(decode("8bit", "utf-32le", &invalid.to_le_bytes()), Err(DecodeError::Charset));
        }
    }
    #[test]
    fn normal_identity_encodings_pass_text_unchanged() {
        for tag in ["", "7BIT", " 8bit ", "BiNaRy"] {
            assert_eq!(decode(tag, "UTF-8", "Grüße\r\n".as_bytes()).unwrap(), "Grüße\r\n");
        }
        assert_eq!(decode("x-uuencode", "", b""), Err(DecodeError::TransferEncoding));
    }
    #[test]
    fn windows_mail_preserves_combining_marks_and_distinguishes_repair_from_import() {
        for (label, bytes, expected) in [
            ("WINDOWS-1255", b"A\xcaB".as_slice(), "A�B"),
            ("windows-1257", b"\x9f", "�"),
            ("windows-1258", b"e\xf2", "e\u{0323}"),
            ("windows-1254", b"\x80", "€"),
            ("ISO-8859-9", b"\x80", "\u{80}"), ("Latin5", b"\x80\xdd", "\u{80}İ"),
            ("l5", b"\x91", "\u{91}"), ("LATIN2", b"\xa1", "Ą"), ("L2", b"\xb1", "ą"),
        ] {
            assert_eq!(decode("8bit", label, bytes).as_deref(), Ok(expected));
            let codec = legacy_display_encoding(label).unwrap();
            assert_eq!(codec.decode(bytes).as_deref(), (!expected.contains('�')).then_some(expected));
        }
        assert!(legacy_display_encoding("tis-620").is_none()); // Not a synonym for Windows-874 in Mail.
    }

    #[test]
    fn owned_utf8_keeps_the_storage_allocation() {
        for (tag, charset, body) in [
            ("8bit", "UTF-8", "Grüße"),
            ("7bit", "us-ascii", "plain text"),
            ("binary", "", "¡Hola!"),
            ("quoted-printable", "", "ordinary unescaped bytes"),
        ] {
            let bytes = body.as_bytes().to_vec();
            let storage = bytes.as_ptr();
            let decoded = decode_owned(tag, charset, false, bytes).unwrap();
            assert_eq!(decoded, body);
            assert_eq!(decoded.as_ptr(), storage);
        }
    }
    #[test]
    fn owned_input_obeys_bom_stateful_and_invalid_encoding_rules() {
        // ISO-2022-JP can be valid as bytewise UTF-8 while containing non-ASCII text.
        for (encoding, charset, input, expected) in [
            ("7bit", "ISO-2022-JP", b"\x1b$B$\x22\x1b(B".as_slice(), "あ"),
            ("binary", "windows-1252", b"\xff\xfeh\0", "h"),
            ("binary", "UTF-8", b"\xef\xbb\xbfa", "a"),
            ("8bit", "UTF-8", b"a\xffb", "a�b"),
            ("8bit", "windows-1251", b"A\x98B", "A�B"),
            ("8bit", "CP1252", b"A\x80\x81\x8dB", "A€��B"),
            ("8bit", "latin1", b"A\x80\x81B", "A\u{80}\u{81}B"),
            ("8bit", "", b"a\x80b", "a€b"),
            ("base64", "Shift_JIS", b"gqA=", "あ"),
            ("quoted-printable", "", b"=C3=A9", "é"),
        ] {
            assert_eq!(decode_owned(encoding, charset, false, input.to_vec()).unwrap(), expected);
        }
        assert_eq!(decode_owned("binary", "bad-charset", false, vec![255]), Err(DecodeError::Charset));
    }
    #[test]
    fn html_hint_keeps_existing_bom_plain_and_unknown_charset_behavior() {
        let tag = b"<meta http-equiv=Content-Type content=\"text/html; charset=windows-1251\">";
        let tail = b"<p>\xd1\x82</p>"; // UTF-8 for Cyrillic т.
        let plain = [tag.as_slice(), tail.as_slice()].concat();
        assert_eq!(decode_owned("8bit", "", false, plain.clone()).unwrap(), std::str::from_utf8(&plain).unwrap());
        let bom = [b"\xef\xbb\xbf".as_slice(), plain.as_slice()].concat();
        assert_eq!(decode_owned("8bit", "", true, bom).unwrap(), std::str::from_utf8(&plain).unwrap());
        let unknown = "<meta http-equiv=Content-Type content=\"text/html; charset=unknown-codec\">т";
        assert_eq!(decode_owned("8bit", "", true, unknown.as_bytes().into()).unwrap(), unknown);
    }
    #[test]
    fn qp_body_handles_wrapping_and_keeps_underscores() {
        assert_eq!(decode("Quoted-Printable", "iso-8859-1",
            b"<p>caf=E9=_x=\r\n_y=3d=\n_z\r\nend==ZZ").unwrap(), "<p>café=_x_y=_z\r\nend==ZZ");
        for mode in [QuotedMode::StoredBody, QuotedMode::WireBody, QuotedMode::HeaderWord] {
            assert!(matches!(quoted_printable(b"plain-body", mode), Some(Cow::Borrowed(_))));
        }
    }
    #[test]
    fn qp_ignores_only_transport_padding() {
        let input = b"a \t\r\nb=20=09= \t\r\nc\nend\t";
        assert_eq!(decode("quoted-printable", "", input).unwrap(), "a\r\nb \tc\nend");
    }
    #[test]
    fn base64_handles_mime_whitespace_and_missing_padding() {
        for (b64, expected) in [("", ""), ("YQ==", "a"), ("YQ", "a"), ("YmM=", "bc"),
                              ("Y\tmM", "bc"), ("TWFu\r\nIE1hbg==", "Man Man")] {
            assert_eq!(decode("base64", "", b64.as_bytes()).unwrap(), expected);
        }
        for bad in ["=", "A", "AB=", "AAA==", "YQ==YQ==", "AAAA=", "AAAA!", "===="] {
            assert_eq!(decode("base64", "", bad.as_bytes()), Err(DecodeError::InvalidBase64));
        }
    }
    #[test]
    fn single_byte_aliases_require_the_same_mime_identity() {
        for n in [1250, 1253, 1254, 1255, 1256, 1257, 1258] {
            let cp = legacy_display_encoding(&format!("Cp{n}")).unwrap();
            assert!(Some(cp) == legacy_display_encoding(&format!("windows-{n}")));
        }
        let oem = legacy_display_encoding("IBM866").unwrap();
        for alias in ["866", "CP866", "csIBM866"] {
            assert!(Some(oem) == legacy_display_encoding(alias));
        }
        for other in ["cp874", "cp-1255", "cp8660", "866 ", "x-ibm866"] {
            assert!(legacy_display_encoding(other).is_none(), "{other}");
        }
        assert!(legacy_display_encoding("cp1254") != legacy_display_encoding("ISO-8859-9"));
    }

    #[test]
    fn charset_decoding_works_after_transfer_decoding() {
        assert_eq!(decode("base64", "Shift_JIS", b"gqA=").unwrap(), "あ");
        assert_eq!(decode("base64", "cp932", b"gqA=").unwrap(), "あ");
        assert_eq!(decode("8bit", "", "¡Hola!".as_bytes()).unwrap(), "¡Hola!");
        assert_eq!(decode("8bit", "us-ascii", b"\x93hello\x94").unwrap(), "“hello”");
        assert_eq!(decode("8bit", "X-no-such-encoding", b"hello").unwrap(), "hello");
        assert_eq!(decode("8bit", "X-no-such-encoding", b"\xff"), Err(DecodeError::Charset));
        assert_eq!(decode("8bit", "UTF-8", b"a\xffb").unwrap(), "a�b");
    }
    #[test]
    fn numbered_jis_fallback_requires_an_ascii_digit_suffix() {
        let jis = b"\x1b$B$\x22\x1b(B";
        assert_eq!(decode("7bit", " \"IsO-2022-Jp-00042\" ", jis).unwrap(), "あ");
        for label in ["iso-2022-jp-", "iso-2022-jp-4a", "iso-2022-jp-+42", "iso-2022-jp-４２",
                      "x-iso-2022-jp-42", "iso-2022-jp-42-0"] {
            assert_eq!(decode("7bit", label, jis).unwrap().as_bytes(), jis, "{label}");
            assert_eq!(decode("8bit", label, &[0xff]), Err(DecodeError::Charset), "{label}");
        }
    }

    #[test]
    fn unicode_bom_wins_over_wrong_or_missing_label() {
        assert_eq!(decode("binary","ISO-8859-1", b"\xff\xfeh\0i\0").unwrap(), "hi");
        assert_eq!(decode("binary","", b"\xfe\xff\0A").unwrap(), "A");
        assert_eq!(decode("8bit","windows-1252", b"\xef\xbb\xbfcaf\xc3\xa9").unwrap(), "café");
    }
}
