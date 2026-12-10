//! MIME charset identities, strict import codecs and cached-display decoding.
use alloc::{borrow::{Cow, ToOwned}, string::String};
use encoding_rs::{Encoding, UTF_8, WINDOWS_1252};

/// Explicit MIME UTF-32. Do not guess it from NUL bytes or a UTF-16LE BOM prefix.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Utf32 { Auto, Big, Little }

impl Utf32 {
    pub fn declared(label: &str) -> Option<Self> {
        if label.eq_ignore_ascii_case("utf-32") { Some(Self::Auto) }
        else if label.eq_ignore_ascii_case("utf-32be") { Some(Self::Big) }
        else if label.eq_ignore_ascii_case("utf-32le") { Some(Self::Little) }
        else { None }
    }

    pub fn text(self, bytes: &[u8]) -> Option<String> {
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
pub fn declared_encoding(label: &str) -> Option<&'static Encoding> {
    if label.eq_ignore_ascii_case("cp932") { Some(encoding_rs::SHIFT_JIS) }
    else if label.eq_ignore_ascii_case("latin9") { Some(encoding_rs::ISO_8859_15) }
    else { Encoding::for_label_no_replacement(label.as_bytes()) }
}

// Keep the MIME identity where the Web table is shared: Latin-5 and
// Windows-1254 disagree on C1 octets and cannot corroborate one another.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum LegacyCharset { Latin5, Table(&'static Encoding), Windows(&'static Encoding) }

pub fn legacy_display_encoding(label: &str) -> Option<LegacyCharset> {
    classify_legacy(label, declared_encoding(label)?)
}

pub(super) fn classify_legacy(label: &str, enc: &'static Encoding) -> Option<LegacyCharset> {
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

pub(super) fn windows_text<'a>(enc: &'static Encoding, bytes: &'a [u8]) -> Cow<'a, str> {
    let (text, _) = enc.decode_without_bom_handling(bytes);
    let unmapped = |c| windows_undefined(enc, c);
    if text.contains(unmapped) { Cow::Owned(text.replace(unmapped, "�")) } else { text }
}

/// The caller has selected a single-byte MIME charset, not a Windows alias.
/// Its Web table emits one BMP scalar per original byte.
pub(super) fn correct_single_byte<'a>(bytes: &[u8], text: Cow<'a, str>, koi8_u: bool) -> Cow<'a, str> {
    if bytes.is_ascii() { return text; }
    Cow::Owned(bytes.iter().zip(text.chars()).map(|(&b, web)| match (koi8_u, b) {
        (true, 0xae) => '╝', (true, 0xbe) => '╬',
        (false, 0x80..=0x9f) => char::from(b), // ISO Latin-1 and Latin-5 preserve C1
        _ => web,
    }).collect())
}

impl LegacyCharset {
    pub fn header_text<const STRICT: bool>(self, bytes: &[u8]) -> Option<Cow<'_, str>> {
        if !STRICT {
            if let Self::Windows(enc) = self { return Some(windows_text(enc, bytes)); }
        }
        self.decode(bytes)
    }

    /// Strict import/Forward must never turn an undefined octet into authored text.
    pub fn decode(self, bytes: &[u8]) -> Option<Cow<'_, str>> {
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
pub fn strict_euc_kr(bytes: &[u8]) -> Option<Cow<'_, str>> {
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
pub fn strict_euc_jp(bytes: &[u8]) -> Option<Cow<'_, str>> {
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
pub fn strict_iso2022_jp(bytes: &[u8]) -> Option<Cow<'_, str>> {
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
pub fn strict_utf16<'a>(label: &str, bytes: &'a [u8]) -> Option<Cow<'a, str>> {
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

pub fn declared_body_encoding(label: &str) -> Option<&'static Encoding> {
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
pub fn is_mail_display_codec(enc: &'static Encoding) -> bool {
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
pub fn html_charset(bytes: &[u8]) -> Option<&str> {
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
        let label = core::str::from_utf8(&line[..=end]).ok()?;
        // An unsupported hint does not invalidate a previously readable part.
        return supported_html_hint(label).then_some(label);
    }
    None
}

/// Decode a cached display body after transfer decoding, reusing owned UTF-8 storage.
pub fn decode_cached(charset: &str, html: bool, body: Cow<'_, [u8]>) -> Option<String> {
    let declared = charset.trim().trim_matches('"');
    if let Some(codec) = Utf32::declared(declared) {
        return codec.text(&body);
    }
    if let Some((enc, n)) = Encoding::for_bom(&body) {
        return Some(enc.decode_without_bom_handling(&body[n..]).0.into_owned());
    }
    let label = if html && charset.is_empty() { html_charset(&body).unwrap_or("") }
        else { declared };
    let assume = label.is_empty() || label == "0" || label.eq_ignore_ascii_case("us-ascii")
        || label.eq_ignore_ascii_case("ascii");
    let enc = if assume { None } else { declared_body_encoding(label) };
    if let Some(enc) = enc.filter(|&e| e != UTF_8) {
        let legacy = classify_legacy(label, enc);
        if let Some(LegacyCharset::Windows(codec)) = legacy {
            return Some(windows_text(codec, &body).into_owned());
        }
        // Web aliases for Latin-1 share the Windows-1252 table but have real C1 characters.
        if enc == encoding_rs::WINDOWS_1251 || (enc == WINDOWS_1252 &&
            (label.eq_ignore_ascii_case("windows-1252") || label.eq_ignore_ascii_case("cp1252"))) {
            return Some(windows_text(enc, &body).into_owned());
        }
        let (text, _) = enc.decode_without_bom_handling(&body);
        let koi8_u = label.eq_ignore_ascii_case("koi8-u");
        let latin = matches!(legacy, Some(LegacyCharset::Latin5))
            || label.eq_ignore_ascii_case("iso-8859-1") || label.eq_ignore_ascii_case("latin1");
        return Some(if latin || koi8_u { correct_single_byte(&body, text, koi8_u) } else { text }.into_owned());
    }
    // UTF-8 or unlabeled UTF-8: reuse the transfer buffer, if there is one.
    // Unknown MIME labels are recoverable when the bytes are already valid UTF-8.
    let bad_utf8 = match body {
        Cow::Borrowed(b) => match core::str::from_utf8(b) {
            Ok(text) => return Some(text.to_owned()),
            Err(_) => Cow::Borrowed(b),
        },
        Cow::Owned(b) => match String::from_utf8(b) {
            Ok(text) => return Some(text),
            Err(e) => Cow::Owned(e.into_bytes()),
        },
    };
    let fallback = if assume { WINDOWS_1252 } else { enc? };
    Some(fallback.decode_without_bom_handling(&bad_utf8).0.into_owned())
}
