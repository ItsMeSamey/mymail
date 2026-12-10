//! RFC 2045/2231 structured header parameters. Code-unit offsets match the mail API.
//! The host supplies charset availability and converts completed byte runs and encoded words.
use alloc::{collections::{BTreeMap, BTreeSet}, format, string::String, vec::Vec};
use core::{ffi::c_void, slice};

const VALUE_ONLY: i32 = 0;
const DECODE: i32 = 2;
type Text = Vec<u16>;

fn ascii(c: u16) -> Option<u8> { u8::try_from(c).ok().filter(u8::is_ascii) }
fn wsp(c: u16) -> bool { matches!(ascii(c), Some(b' ' | b'\t' | b'\r' | b'\n')) }
pub(super) fn token(c: u16) -> bool {
    matches!(ascii(c), Some(c) if c.is_ascii_graphic() && !b"()<>@,;:\\\"/[]?=".contains(&c))
}

struct Error { message: Text, at: usize }
struct Cursor<'a> { text: &'a [u16], at: usize }

impl<'a> Cursor<'a> {
    fn new(text: &'a [u16]) -> Self { Self { text, at: 0 } }
    fn peek(&self) -> Option<u16> { self.text.get(self.at).copied() }
    fn error(&self, message: &str) -> Error { Error { message: message.encode_utf16().collect(), at: self.at } }
    fn take(&mut self) -> Result<u16, Error> {
        let c = self.peek().ok_or_else(|| self.error("End of input reached unexpectedly"))?;
        self.at += 1;
        Ok(c)
    }
    fn expect(&mut self, c: u8) -> Result<(), Error> {
        if self.peek() != Some(c.into()) {
            return Err(self.error(&format!("Expected '{}' ({c})", char::from(c))));
        }
        self.at += 1;
        Ok(())
    }
    fn comment(&mut self) -> Result<(), Error> {
        self.at += 1;
        let mut depth = 1;
        while depth != 0 && self.peek().is_some() {
            let c = self.take()?;
            match ascii(c) {
                Some(b'(') => depth += 1,
                Some(b')') => depth -= 1,
                Some(b'\\') => self.at += 1,
                Some(33..=126) => (),
                _ if wsp(c) => (),
                _ => {
                    self.at -= 1;
                    let mut message: Text = "Unexpected '".encode_utf16().collect();
                    message.push(c);
                    message.extend(format!("' ({c}) in comment").encode_utf16());
                    return Err(Error { message, at: self.at });
                }
            }
        }
        Ok(())
    }
    fn skip_cfws(&mut self) -> Result<(), Error> {
        while let Some(c) = self.peek() {
            if wsp(c) { self.at += 1; }
            else if c == u16::from(b'(') { self.comment()?; }
            else { break; }
        }
        Ok(())
    }
    fn header(&mut self) -> Result<Text, Error> {
        let mut out = Text::new();
        let mut space = false;
        while let Some(c) = self.peek() {
            if c == u16::from(b';') { break; }
            if c == u16::from(b'(') { self.comment()?; continue; }
            self.at += 1;
            if wsp(c) { space = true; continue; }
            if space && !out.is_empty() { out.push(u16::from(b' ')); }
            out.push(c);
            space = false;
        }
        Ok(out)
    }
    fn token(&mut self) -> Result<&'a [u16], Error> {
        self.skip_cfws()?;
        let start = self.at;
        while self.peek().is_some_and(token) { self.at += 1; }
        if start == self.at { return Err(self.error("At least one character expected in token")); }
        Ok(&self.text[start..self.at])
    }
    fn parameter(&mut self) -> Result<Field, Error> {
        self.expect(b';')?;
        let name = self.token()?.iter().map(|c| char::from((*c as u8).to_ascii_lowercase())).collect();
        self.skip_cfws()?;
        self.expect(b'=')?;
        self.skip_cfws()?;
        if self.peek() != Some(u16::from(b'"')) {
            return Ok(Field { name, text: self.token()?.to_vec(), quoted: false });
        }
        self.at += 1;
        let mut text = Text::new();
        while let Some(c) = self.peek() {
            if c == u16::from(b'"') { break; }
            self.at += 1;
            match ascii(c) {
                Some(b'\r' | b'\n') => (),
                Some(b'\\') => text.push(self.take()?),
                _ => text.push(c),
            }
        }
        self.expect(b'"')?;
        Ok(Field { name, text, quoted: true })
    }
    fn hex(&mut self) -> Result<u8, Error> {
        let c = self.take()?;
        ascii(c).and_then(|v| char::from(v).to_digit(16)).map(|v| v as u8)
            .ok_or_else(|| Error { message: "Expected hex character".encode_utf16().collect(), at: self.at - 1 })
    }
    fn octets(&mut self) -> Result<Vec<u8>, Error> {
        let mut out = Vec::new();
        while let Some(c) = self.peek() {
            self.at += 1;
            if c == u16::from(b'%') { out.push((self.hex()? << 4) | self.hex()?); }
            else if token(c) && !matches!(ascii(c), Some(b'*' | b'\'')) { out.push(c as u8); }
            else { break; }
        }
        Ok(out)
    }
}

struct Field { name: String, text: Text, quoted: bool }
enum Part<'a> { Literal(&'a [u16]), Bytes(Vec<u8>), Initial(&'a [u16], Vec<u8>) }
struct Section<'a> { index: Option<i32>, field: &'a Field, part: Part<'a> }

fn section<'a>(field: &'a Field, supported: &mut impl FnMut(&[u16]) -> bool)
    -> Result<Option<(&'a str, Section<'a>)>, Error>
{
    let Some((name, suffix)) = field.name.split_once('*') else { return Ok(None) };
    let extended = field.name.ends_with('*');
    if extended && field.quoted { return Ok(None); }
    let number = suffix.strip_suffix('*').unwrap_or(suffix);
    let index = if suffix.is_empty() { None } else {
        if number.is_empty() || number.len() > 1 && number.starts_with('0') ||
            !number.bytes().all(|b| b.is_ascii_digit()) { return Ok(None); }
        let Ok(n) = number.parse::<i32>() else { return Ok(None) };
        Some(n)
    };
    let part = if !extended { Part::Literal(&field.text) }
    else if index.unwrap_or(0) == 0 {
        let mut input = Cursor::new(&field.text);
        let quote = u16::from(b'\'');
        let Some(first) = field.text.iter().position(|c| *c == quote) else { return Ok(None) };
        let Some(second) = field.text[first + 1..].iter().position(|c| *c == quote) else { return Ok(None) };
        let charset = &field.text[..first];
        input.at = first + second + 2;
        if charset.is_empty() || !supported(charset) { Part::Literal(&field.text[input.at..]) }
        else {
            let Ok(bytes) = input.octets() else { return Ok(None) };
            Part::Initial(charset, bytes)
        }
    } else { Part::Bytes(Cursor::new(&field.text).octets()?) };
    Ok(Some((name, Section { index, field, part })))
}

// A single UTF-16 result crosses JNI. Length pairs permit any literal code unit in field values.
// Kotlin projects these records into MimeValue and invokes the installed charset providers.
#[repr(u16)]
enum Record { Plain = 1, Word, Ignored, Extended, Bytes, Literal, End, ParseError }
struct Wire(Text);
impl Wire {
    fn length(&mut self, len: usize) {
        self.0.extend_from_slice(&[(len >> 16) as u16, len as u16]);
    }
    fn text(&mut self, text: &[u16]) { self.length(text.len()); self.0.extend_from_slice(text); }
    fn named(&mut self, tag: Record, name: &str, text: &[u16]) {
        self.0.push(tag as u16);
        self.length(name.len());
        self.0.extend(name.bytes().map(u16::from));
        self.text(text);
    }
    fn bytes(&mut self, bytes: &mut Vec<u8>) {
        if bytes.is_empty() { return; }
        self.0.push(Record::Bytes as u16);
        self.length(bytes.len());
        self.0.extend(bytes.drain(..).map(u16::from));
    }
}

fn reconstruct(fields: &[Field], wire: &mut Wire, supported: &mut impl FnMut(&[u16]) -> bool)
    -> Result<(), Error>
{
    let mut positions = BTreeMap::new();
    let mut groups: Vec<(&str, Vec<Section>)> = Vec::new();
    let mut singles = Vec::new();
    for field in fields {
        if let Some((name, part)) = section(field, supported)? {
            let pos = *positions.entry(name).or_insert_with(|| {
                groups.push((name, Vec::new()));
                groups.len() - 1
            });
            groups[pos].1.push(part);
        } else { singles.push(field); }
    }
    let mut published: BTreeSet<&str> = BTreeSet::new();
    for (name, mut parts) in groups {
        if !valid_group(&mut parts) {
            for p in parts {
                published.insert(&p.field.name);
                wire.named(Record::Plain, &p.field.name, &p.field.text);
            }
            continue;
        }
        published.insert(name);
        if let Part::Initial(charset, _) = &parts[0].part {
            wire.named(Record::Extended, name, charset);
            let mut bytes = Vec::new();
            for p in parts {
                match p.part {
                    Part::Initial(_, data) | Part::Bytes(data) => bytes.extend(data),
                    Part::Literal(text) => {
                        wire.bytes(&mut bytes);
                        wire.0.push(Record::Literal as u16);
                        wire.text(text);
                    }
                }
            }
            wire.bytes(&mut bytes);
            wire.0.push(Record::End as u16);
        } else {
            let mut text = Text::new();
            for p in parts {
                if let Part::Literal(value) = p.part { text.extend_from_slice(value); }
            }
            wire.named(Record::Plain, name, &text);
        }
    }
    for field in singles {
        let tag = if published.contains(field.name.as_str()) { Record::Ignored } else { Record::Word };
        wire.named(tag, &field.name, &field.text);
    }
    Ok(())
}

fn valid_group(parts: &mut [Section<'_>]) -> bool {
    parts.sort_by_key(|p| p.index);
    if parts.len() == 1 { return parts[0].index.unwrap_or(0) == 0; }
    let extended = matches!(parts[0].part, Part::Initial(..));
    parts.iter().enumerate().all(|(i, p)| p.index == Some(i as i32) &&
        (extended || !matches!(p.part, Part::Bytes(_))))
}

fn fields(cursor: &mut Cursor<'_>, mut ignored: impl FnMut(&Field)) -> (Vec<Field>, Option<usize>) {
    let mut positions: BTreeMap<String, usize> = BTreeMap::new();
    let mut fields: Vec<Option<Field>> = Vec::new();
    let mut error_at = None;
    while cursor.peek().is_some() {
        let field = match cursor.parameter() { Ok(f) => f, Err(e) => { error_at = Some(e.at); break; } };
        if let Some(pos) = positions.get(&field.name) {
            if let Some(prior) = fields[*pos].take() { ignored(&prior); }
            ignored(&field);
        } else {
            positions.insert(field.name.clone(), fields.len());
            fields.push(Some(field));
        }
        if let Err(e) = cursor.skip_cfws() { error_at = Some(e.at); break; }
    }
    (fields.into_iter().flatten().collect(), error_at)
}

/// Whether the disposition is "attachment" and whether Android's parameter map
/// contains "filename". No filename text, encoded word or attachment body is decoded.
#[cfg(any(feature = "inbox-preview", feature = "mime-structure", test))]
pub fn attachment_disposition(raw: &str) -> Option<(bool, bool)> {
    if !raw.is_empty() && raw.bytes().all(|b| token(b.into())) {
        return Some((raw.eq_ignore_ascii_case("attachment"), false));
    }
    let units: Text = raw.encode_utf16().collect();
    let mut cursor = Cursor::new(&units);
    let kind = cursor.header().ok()?;
    if kind.is_empty() || !kind.iter().copied().all(token) { return None; }
    let attached = kind.len() == b"attachment".len() && kind.iter().zip(b"attachment")
        .all(|(&c, a)| ascii(c).is_some_and(|v| v.eq_ignore_ascii_case(a)));
    if cursor.peek().is_none() { return Some((attached, false)); }
    let (fields, error) = fields(&mut cursor, |_| ());
    if error.is_some() { return None; }
    if fields.iter().any(|f| f.name == "filename") { return Some((attached, true)); }
    let published = |assume_supported: bool| -> Option<(bool, bool)> {
        let mut uncertain_charset = false;
        let mut sections = Vec::new();
        for field in fields.iter().filter(|f| f.name.starts_with("filename*")) {
            if let Some((_, part)) = section(field, &mut |cs| {
                // The selected Android Java charsets are required. For optional providers
                // do not claim a key when its existence depends on charset support.
                let name = String::from_utf16_lossy(cs);
                if ["utf-8", "us-ascii", "iso-8859-1", "utf-16", "utf-16be", "utf-16le"].iter()
                    .any(|s| name.eq_ignore_ascii_case(s)) { true }
                else { uncertain_charset = true; assume_supported }
            }).ok()? { sections.push(part); }
        }
        Some((!sections.is_empty() && valid_group(&mut sections), uncertain_charset))
    };
    let (with, uncertain) = published(true)?;
    (!uncertain || with == published(false)?.0).then_some((attached, with))
}

fn parse(input: &[u16], mode: i32, mut supported: impl FnMut(&[u16]) -> bool) -> Result<Text, Error> {
    let mut cursor = Cursor::new(input);
    let value = cursor.header()?;
    if mode == VALUE_ONLY { return Ok(value); }
    let mut wire = Wire(Vec::new());
    wire.text(&value);
    let (fields, error_at) = fields(&mut cursor, |f| wire.named(Record::Ignored, &f.name, &f.text));
    if mode == DECODE { reconstruct(&fields, &mut wire, &mut supported)?; }
    else { for field in fields { wire.named(Record::Plain, &field.name, &field.text); } }
    if let Some(at) = error_at { wire.0.push(Record::ParseError as u16); wire.length(at); }
    Ok(wire.0)
}

/// Extract a structured MIME header's main value without decoding parameters,
/// matching the legacy parser's VALUE_ONLY profile.
#[cfg(feature = "mime-structure")]
pub fn mime_header_value(raw: &str) -> Result<String, ()> {
    let units: Vec<_> = raw.encode_utf16().collect();
    let value = Cursor::new(&units).header().map_err(|_| ())?;
    String::from_utf16(&value).map_err(|_| ())
}

/// Input and result use JVM UTF-16 code units. Callbacks borrow slices only for the duration of the call.
///
/// # Safety
/// The caller supplies readable input and synchronous callbacks valid for this context.
#[no_mangle]
pub unsafe extern "C" fn mail_mime_params_v1(input: *const u16, len: usize, mode: i32, context: *mut c_void,
    supports: unsafe extern "C" fn(*mut c_void, *const u16, usize) -> bool,
    finish: unsafe extern "C" fn(*mut c_void, *const u16, usize, i32)) {
    let text = if len == 0 { &[] } else { unsafe { slice::from_raw_parts(input, len) } };
    match parse(text, mode, |name| unsafe { supports(context, name.as_ptr(), name.len()) }) {
        Ok(result) => unsafe { finish(context, result.as_ptr(), result.len(), -1) },
        Err(error) => {
            let message = error.message;
            unsafe { finish(context, message.as_ptr(), message.len(), error.at as i32) };
        }
    }
}

/// Native RFC2231/RFC2047 parameter projection using the same parser and
/// continuation reconstruction as the legacy ABI. Unsupported charset behavior
/// remains the parser's literal fallback. A trailing malformed parameter keeps
/// parameters already decoded, matching MimeValue.parameters plus its error offset.
#[cfg(feature = "charset")]
pub fn decoded_parameter(raw: &str, name: &str) -> Result<Option<String>, ()> {
    use crate::message_domain::{charset, header_words};
    fn take<'a>(wire: &mut &'a [u16]) -> Result<&'a [u16], ()> {
        if wire.len() < 2 { return Err(()); }
        let length = ((wire[0] as usize) << 16) | wire[1] as usize;
        let tail = &wire[2..];
        let value = tail.get(..length).ok_or(())?;
        *wire = &tail[length..];
        Ok(value)
    }
    if name.is_empty() || !name.encode_utf16().all(token) { return Err(()); }
    let units: Text = raw.encode_utf16().collect();
    let encoded = parse(&units, DECODE, |label| {
        String::from_utf16(label).ok().is_some_and(|label| charset::decode_supported_word(&[], &label, None).is_some())
    }).map_err(|_| ())?;
    let mut wire = encoded.as_slice();
    let _base = take(&mut wire)?;
    let mut result = None;
    while let Some((&tag, rest)) = wire.split_first() {
        wire = rest;
        if tag == Record::ParseError as u16 {
            // The legacy object retains prior parameters and records this UTF-16
            // offset separately; it does not throw away the decoded prefix.
            wire = wire.get(2..).ok_or(())?;
            continue;
        }
        if ![Record::Plain as u16, Record::Word as u16, Record::Ignored as u16, Record::Extended as u16].contains(&tag) { return Err(()); }
        let key = String::from_utf16(take(&mut wire)?).map_err(|_| ())?;
        let value = String::from_utf16(take(&mut wire)?).map_err(|_| ())?;
        let wanted = key.eq_ignore_ascii_case(name);
        if tag == Record::Extended as u16 {
            let charset_name = value;
            let mut text = String::new();
            loop {
                let (&segment, rest) = wire.split_first().ok_or(())?;
                wire = rest;
                if segment == Record::End as u16 { break; }
                let data = take(&mut wire)?;
                if segment == Record::Bytes as u16 {
                    if wanted {
                        let bytes: Vec<u8> = data.iter().map(|v| u8::try_from(*v)).collect::<Result<_, _>>().map_err(|_| ())?;
                        text.push_str(&charset::decode_message(&bytes, Some(&charset_name), None).map_err(|_| ())?);
                    }
                } else if segment == Record::Literal as u16 {
                    if wanted { text.push_str(&String::from_utf16(data).map_err(|_| ())?); }
                } else { return Err(()); }
            }
            if wanted { result = Some(text); }
        } else if wanted && tag != Record::Ignored as u16 {
            result = Some(if tag == Record::Word as u16 { header_words::decode(&value) } else { value });
        }
    }
    Ok(result)
}

/// PartExtensions.charset uses basic parameters, accepting duplicate charset
/// declarations only when their values agree case-insensitively. A malformed
/// later parameter does not discard fields the legacy parser already returned.
#[cfg(feature = "charset")]
pub fn basic_charset(raw: &str) -> Result<Option<String>, ()> {
    let units: Text = raw.encode_utf16().collect();
    let mut cursor = Cursor::new(&units);
    cursor.header().map_err(|_| ())?;
    let mut duplicates = Vec::new();
    let (parameters, _) = fields(&mut cursor, |field| {
        if field.name == "charset" { duplicates.push(field.text.clone()); }
    });
    if let Some(field) = parameters.iter().find(|field| field.name == "charset") {
        return String::from_utf16(&field.text).map(Some).map_err(|_| ());
    }
    let mut value: Option<String> = None;
    for duplicate in duplicates {
        let next = String::from_utf16(&duplicate).map_err(|_| ())?.to_lowercase();
        if value.as_ref().is_some_and(|value| value != &next) { return Ok(None); }
        value = Some(next);
    }
    Ok(value)
}
