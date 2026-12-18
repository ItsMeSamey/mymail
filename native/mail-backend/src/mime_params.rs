//! RFC 2045/2231 structured header parameters. Code-unit offsets match the mail API.
//! The host supplies charset availability and converts completed byte runs and encoded words.
use alloc::{collections::{BTreeMap, BTreeSet}, format, string::String, vec::Vec};
type Text = Vec<u16>;

fn ascii(c: u16) -> Option<u8> { u8::try_from(c).ok().filter(u8::is_ascii) }
fn wsp(c: u16) -> bool { matches!(ascii(c), Some(b' ' | b'\t' | b'\r' | b'\n')) }
pub(super) fn token(c: u16) -> bool {
    matches!(ascii(c), Some(c) if c.is_ascii_graphic() && !b"()<>@,;:\\\"/[]?=".contains(&c))
}

#[cfg_attr(test, derive(Debug, PartialEq))]
pub struct Error { pub message: Text, pub at: usize }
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

/// Ordered, typed output. Byte runs stay bytes until the host charset decoder;
/// literals and offsets stay in original UTF-16 units, including isolated surrogates.
#[cfg_attr(test, derive(Debug, PartialEq))]
pub enum Run { Bytes(Vec<u8>), Literal(Text) }

#[cfg_attr(test, derive(Debug, PartialEq))]
pub enum Value {
    Plain(Text),
    Word(Text),
    Extended { charset: Text, runs: Vec<Run> },
}

#[cfg_attr(test, derive(Debug, PartialEq))]
pub struct Header {
    pub value: Text,
    pub parameters: Vec<(String, Value)>,
    pub ignored: Vec<(String, Text)>,
    pub error_at: Option<usize>,
}

impl Header {
    pub fn get(&self, name: &str) -> Option<&Value> {
        self.parameters.iter().rev().find(|(key, _)| key.eq_ignore_ascii_case(name)).map(|(_, value)| value)
    }

    /// A recognized filename (even empty) excludes the textual body. Android
    /// uses the successfully parsed prefix even if a later parameter is malformed.
    pub fn excludes_text_body(&self) -> bool {
        is_attachment(&self.value) || self.get("filename").is_some()
    }

    /// Preserve a single declaration exactly. Only duplicate declarations are
    /// lowercased, and conflicting values never invent a charset. Non-ASCII
    /// labels go to the host intact, including isolated Java code units.
    pub fn basic_charset<E>(self, mut lowercase: impl FnMut(Text) -> Result<Text, E>) -> Result<Option<Text>, E> {
        for (name, value) in self.parameters {
            if name == "charset" {
                if let Value::Plain(raw) = value { return Ok(Some(raw)); }
            }
        }
        let mut agreed = None;
        for (name, mut raw) in self.ignored {
            if name != "charset" { continue; }
            let next = if raw.iter().all(|&c| c <= 127) {
                for c in &mut raw { *c = u16::from((*c as u8).to_ascii_lowercase()); }
                raw
            } else {
                lowercase(raw)?
            };
            if agreed.as_ref().is_some_and(|prior| prior != &next) { return Ok(None); }
            agreed = Some(next);
        }
        Ok(agreed)
    }

    /// Reader only. Forward admission is deliberately stricter. A host only
    /// decodes encoded words or RFC2231 byte runs for the two relevant keys.
    pub fn flowed<E>(&self, android: bool, mut decoded: impl FnMut(&Value, &[u8]) -> Result<bool, E>)
        -> Result<Option<bool>, E>
    {
        // Java equalsIgnoreCase also admits dotted/dotless I in "plain".
        let plain = b"text/plain";
        if self.value.len() != plain.len() || !self.value.iter().zip(plain).all(|(&c, b)| {
            ascii(c).is_some_and(|v| v.eq_ignore_ascii_case(b))
                || android && *b == b'i' && matches!(c, 0x130 | 0x131)
        }) { return Ok(None); }
        let mut matches = |name: &str, expected: &[u8]| match self.get(name) {
            None => Ok(false),
            Some(v @ Value::Extended { .. }) => decoded(v, expected),
            Some(v @ Value::Word(raw)) if raw.windows(2).any(|w| w == [61, 63]) => decoded(v, expected),
            Some(Value::Word(raw) | Value::Plain(raw)) => Ok(ascii_eq(raw, expected)),
        };
        if !matches("format", b"flowed")? { return Ok(None); }
        Ok(Some(matches("delsp", b"yes")?))
    }
}

pub fn ascii_eq(raw: &[u16], expected: &[u8]) -> bool {
    raw.len() == expected.len() && raw.iter().zip(expected)
        .all(|(&c, b)| ascii(c).is_some_and(|v| v.eq_ignore_ascii_case(b)))
}

fn is_attachment(kind: &[u16]) -> bool {
    ascii_eq(kind, b"attachment")
}

fn reconstruct(fields: &[Field], header: &mut Header, supported: &mut impl FnMut(&[u16]) -> bool)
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
                header.parameters.push((p.field.name.clone(), Value::Plain(p.field.text.clone())));
            }
            continue;
        }
        published.insert(name);
        if let Part::Initial(charset, _) = &parts[0].part {
            let charset = charset.to_vec();
            let mut runs = Vec::new();
            for p in parts {
                match p.part {
                    Part::Initial(_, mut bytes) | Part::Bytes(mut bytes) => {
                        if bytes.is_empty() { continue; }
                        // A scalar may be split between adjacent percent-encoded sections.
                        if let Some(Run::Bytes(prior)) = runs.last_mut() { prior.append(&mut bytes); }
                        else { runs.push(Run::Bytes(bytes)); }
                    }
                    Part::Literal(text) => runs.push(Run::Literal(text.to_vec())),
                }
            }
            header.parameters.push((name.into(), Value::Extended { charset, runs }));
        } else {
            let mut text = Text::new();
            for p in parts {
                if let Part::Literal(value) = p.part { text.extend_from_slice(value); }
            }
            header.parameters.push((name.into(), Value::Plain(text)));
        }
    }
    for field in singles {
        if published.contains(field.name.as_str()) {
            header.ignored.push((field.name.clone(), field.text.clone()));
        } else {
            header.parameters.push((field.name.clone(), Value::Word(field.text.clone())));
        }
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

fn fields(cursor: &mut Cursor<'_>, mut ignored: impl FnMut(Field)) -> (Vec<Field>, Option<usize>) {
    let mut positions: BTreeMap<String, usize> = BTreeMap::new();
    let mut fields: Vec<Option<Field>> = Vec::new();
    let mut error_at = None;
    while cursor.peek().is_some() {
        let field = match cursor.parameter() { Ok(f) => f, Err(e) => { error_at = Some(e.at); break; } };
        if let Some(pos) = positions.get(&field.name) {
            if let Some(prior) = fields[*pos].take() { ignored(prior); }
            ignored(field);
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
    let attached = is_attachment(&kind);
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

pub fn main_value(input: &[u16]) -> Result<Text, Error> {
    Cursor::new(input).header()
}

pub fn parse(input: &[u16], extended: bool, mut supported: impl FnMut(&[u16]) -> bool)
    -> Result<Header, Error>
{
    let mut cursor = Cursor::new(input);
    let value = cursor.header()?;
    let mut ignored = Vec::new();
    let (fields, error_at) = fields(&mut cursor, |f| ignored.push((f.name, f.text)));
    let mut header = Header { value, parameters: Vec::new(), ignored, error_at };
    if extended && fields.iter().any(|field| field.name.contains('*')) {
        reconstruct(&fields, &mut header, &mut supported)?;
    } else {
        // The overwhelmingly common case needs neither grouping nor a second
        // copy of every literal, and never queries a platform charset provider.
        header.parameters = fields.into_iter().map(|f| {
            (f.name, if extended { Value::Word(f.text) } else { Value::Plain(f.text) })
        }).collect();
    }
    Ok(header)
}

/// Extract a structured MIME header's main value without decoding parameters,
/// matching the legacy parser's VALUE_ONLY profile.
#[cfg(feature = "mime-structure")]
pub fn mime_header_value(raw: &str) -> Result<String, ()> {
    let units: Vec<_> = raw.encode_utf16().collect();
    let value = Cursor::new(&units).header().map_err(|_| ())?;
    String::from_utf16(&value).map_err(|_| ())
}

/// Native RFC2231/RFC2047 parameter projection. Only decode the selected value;
/// the typed parser retains unsupported labels literally and preserves the prefix
/// before a malformed trailing parameter, just like Android's MimeValue.
#[cfg(feature = "charset")]
pub fn decoded_parameter(raw: &str, name: &str) -> Result<Option<String>, ()> {
    if name.is_empty() || !name.encode_utf16().all(token) { return Err(()); }
    parameter_value(&native_header(raw)?, name)
}

#[cfg(feature = "charset")]
pub(crate) fn native_header(raw: &str) -> Result<Header, ()> {
    use crate::message_domain::charset;
    let units: Text = raw.encode_utf16().collect();
    parse(&units, true, |label| {
        String::from_utf16(label).ok().is_some_and(|label| charset::decode_supported_word(&[], &label, None).is_some())
    }).map_err(|_| ())
}

#[cfg(feature = "charset")]
pub(crate) fn parameter_value(header: &Header, name: &str) -> Result<Option<String>, ()> {
    use crate::message_domain::{charset, header_words};
    let Some(value) = header.get(name) else { return Ok(None) };
    Ok(Some(match value {
        Value::Plain(text) => String::from_utf16(text).map_err(|_| ())?,
        Value::Word(text) => header_words::decode(&String::from_utf16(text).map_err(|_| ())?),
        Value::Extended { charset: label, runs } => {
            let name = String::from_utf16(label).map_err(|_| ())?;
            let mut text = String::new();
            for run in runs {
                match run {
                    Run::Bytes(data) => text.push_str(&charset::decode_message(data, Some(&name), None).map_err(|_| ())?),
                    Run::Literal(data) => text.push_str(&String::from_utf16(data).map_err(|_| ())?),
                }
            }
            text
        }
    }))
}

/// PartExtensions.charset uses basic parameters, accepting duplicate charset
/// declarations only when their values agree case-insensitively. A malformed
/// later parameter does not discard fields the legacy parser already returned.
#[cfg(feature = "charset")]
pub fn basic_charset(raw: &str) -> Result<Option<String>, ()> {
    let units: Text = raw.encode_utf16().collect();
    let header = parse(&units, false, |_| false).map_err(|_| ())?;
    header.basic_charset(|raw| {
        let label = String::from_utf16(&raw).map_err(|_| ())?;
        Ok::<_, ()>(label.to_lowercase().encode_utf16().collect())
    })?.map(|units| String::from_utf16(&units).map_err(|_| ())).transpose()
}

#[cfg(test)]
mod projection_tests {
    use super::*;

    fn units(text: &str) -> Text { text.encode_utf16().collect() }

    #[test]
    fn basic_charset_agreement_preserves_single_and_ignores_extended() {
        let charset = |s: &str| parse(&units(s), false, |_| panic!()).unwrap()
            .basic_charset(|raw| Ok::<_, ()>(units(&String::from_utf16(&raw).unwrap().to_lowercase()))).unwrap();
        assert_eq!(charset("text/plain; charset=UTF-8; charset*=x"), Some(units("UTF-8")));
        assert_eq!(charset("text/plain; charset=UTF-8; CHARSET=utf-8; trailing="), Some(units("utf-8")));
        assert_eq!(charset("text/plain; charset=UTF-8; CHARSET=ascii"), None);
    }

    #[test]
    fn duplicate_charset_only_delegates_complete_non_ascii_labels() {
        let ascii = |s: &str| parse(&units(s), false, |_| panic!()).unwrap()
            .basic_charset::<()>(|_| panic!("ASCII needs no host codec")).unwrap();
        assert_eq!(ascii("text/plain; charset=UTF-8"), Some(units("UTF-8")));
        assert_eq!(ascii("text/plain; charset=UTF-8; charset=utf-8; tail="), Some(units("utf-8")));
        assert_eq!(ascii("text/plain; charset=ASCII; charset=UTF-8"), None);

        let mut header = parse(&units("text/plain"), false, |_| panic!()).unwrap();
        let mut mixed = units("ABC");
        mixed.push(0xd800);
        header.ignored.push((String::from("charset"), mixed.clone()));
        header.ignored.push((String::from("charset"), units("UTF-8")));
        let agreed = header.basic_charset(|raw| {
            assert_eq!(raw, mixed);
            Ok::<_, ()>(units("utf-8"))
        }).unwrap();
        assert_eq!(agreed, Some(units("utf-8")));
    }

    #[test]
    fn flowed_does_not_decode_irrelevant_or_suppressed_parameters() {
        let mode = |s: &str, android| parse(&units(s), true, |_| true).unwrap()
            .flowed::<()>(android, |_, _| panic!()).unwrap();
        assert_eq!(mode("text/plain; format=flowed; name*=UTF-8''%41; delsp=yes; delsp=no", false), Some(false));
        assert_eq!(mode("text/plain; format=flowed; format=fixed; delsp*=UTF-8''yes", true), None);
        assert_eq!(mode("TEXT/PLAİN; FORMAT=FLOWED; delsp=Yes", true), Some(true));
        assert_eq!(mode("TEXT/PLAİN; FORMAT=FLOWED", false), None);
    }

    #[test]
    fn order_and_collisions_keep_ignored_values_and_error_offset() {
        let raw = "inline; z=z; x=1; filename=f; X=2; filename*1=b; x=3; filename*0=a; bad=";
        let header = parse(&units(raw), true, |_| false).unwrap();
        assert_eq!(header.parameters, alloc::vec![
            ("filename".into(), Value::Plain(units("ab"))), ("z".into(), Value::Word(units("z"))),
        ]);
        assert_eq!(header.ignored, alloc::vec![
            ("x".into(), units("1")), ("x".into(), units("2")), ("x".into(), units("3")),
            ("filename".into(), units("f")),
        ]);
        assert_eq!(header.error_at, Some(raw.len()));
        assert!(header.excludes_text_body());
        assert!(!parse(&units("inline; filename=1; filename=2"), true, |_| false).unwrap().excludes_text_body());
        assert!(parse(&units("ATTACHMENT (comment)"), true, |_| false).unwrap().excludes_text_body());
    }

    #[test]
    fn encoded_scalar_spans_octet_sections_but_not_literal() {
        let raw = units("inline; name*0*=UTF-8''%E2; name*1*=%82%AC; name*2=x; name*3*=%21");
        let parsed = parse(&raw, true, |_| true).unwrap();
        assert_eq!(parsed.get("NAME"), Some(&Value::Extended {
            charset: units("UTF-8"), runs: alloc::vec![
                Run::Bytes(alloc::vec![0xe2, 0x82, 0xac]), Run::Literal(units("x")), Run::Bytes(alloc::vec![33]),
            ],
        }));
        let unknown = parse(&units("inline; filename*=other''%41"), true, |_| false).unwrap();
        assert_eq!(unknown.get("filename"), Some(&Value::Plain(units("%41"))));
        assert!(parse(&units("inline; name*1*=%"), true, |_| true).is_err());
    }

    #[test]
    fn basic_mode_never_probes_charset_or_repairs_utf16() {
        let mut raw = units("text/plain; x*=bogus''%FF; q=\"");
        raw.extend([0xd800, 0, 0xdc00, 34]);
        let header = parse(&raw, false, |_| panic!()).unwrap();
        assert_eq!(header.get("q"), Some(&Value::Plain(alloc::vec![0xd800, 0, 0xdc00])));
        assert_eq!(header.get("x*"), Some(&Value::Plain(units("bogus''%FF"))));
    }
}
