//! Ordered wire headers; interpreting any particular field belongs to its consumer.

use alloc::{string::String, vec::Vec};
use core::{ops::Range, str};

use crate::mime_structure::{header_line, MAX_HEADERS};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum HeaderError {
    TooLarge,
    MissingSeparator,
    InvalidField,
    OrphanContinuation,
}

/// A header field in its original spelling, with both wire and unfolded values.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct HeaderField {
    name: String,
    raw_value: Vec<u8>,
    trimmed: Range<usize>,
    unfolded: Option<Vec<u8>>,
}

impl HeaderField {
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Exact bytes after the colon through the last physical line, without its
    /// final line ending. Intermediate line endings and whitespace are retained.
    pub fn raw_value(&self) -> &[u8] {
        &self.raw_value
    }

    /// Trim the complete raw value without removing fold line endings.
    pub fn raw_trimmed_value(&self) -> &[u8] {
        &self.raw_value[self.trimmed.clone()]
    }

    /// Trim the complete field value and remove fold line endings, preserving
    /// continuation whitespace. Encoded words are not decoded here.
    pub fn unfolded_value(&self) -> &[u8] {
        self.unfolded.as_deref().unwrap_or_else(|| self.raw_trimmed_value())
    }

    /// Unfolded UTF-8 text if present; invalid UTF-8 is still available as bytes.
    pub fn text(&self) -> Option<&str> {
        str::from_utf8(self.unfolded_value()).ok()
    }

    fn new(name: String, raw_value: &[u8], stored: bool) -> Self {
        let (start, value) = match str::from_utf8(raw_value) {
            Ok(text) => {
                let whitespace = |c: char| {
                    (c.is_whitespace() && c != '\u{85}') || matches!(c, '\u{1c}'..='\u{1f}')
                };
                let leading_trimmed = text.trim_start_matches(whitespace);
                (text.len() - leading_trimmed.len(), leading_trimmed.trim_end_matches(whitespace).as_bytes())
            }
            Err(_) => {
                let whitespace = |byte| matches!(byte, b' ' | b'\t' | b'\r' | b'\n');
                let start = raw_value.iter().position(|&b| !whitespace(b)).unwrap_or(raw_value.len());
                let end = raw_value.iter().rposition(|&b| !whitespace(b)).map_or(start, |i| i + 1);
                (start, &raw_value[start..end])
            }
        };
        let unfolded = if stored {
            value.iter().any(|&b| matches!(b, b'\r' | b'\n')).then(|| {
                value.iter().copied().filter(|&b| !matches!(b, b'\r' | b'\n')).collect()
            })
        } else {
            value.contains(&b'\n').then(|| {
                let mut parts = value.split(|&b| b == b'\n').peekable();
                let mut bytes = Vec::with_capacity(value.len());
                while let Some(line) = parts.next() {
                    let line = if parts.peek().is_some() { line.strip_suffix(b"\r").unwrap_or(line) } else { line };
                    bytes.extend_from_slice(line);
                }
                bytes
            })
        };
        Self {
            name,
            raw_value: raw_value.into(),
            trimmed: start..start + value.len(),
            unfolded,
        }
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct Headers {
    fields: Vec<HeaderField>,
}

impl Headers {
    /// Parse the header block of a complete RFC message. The empty separator
    /// line counts toward the header budget; the body is returned untouched.
    pub fn parse(raw: &[u8]) -> Result<(Self, &[u8]), HeaderError> {
        let mut rest = raw;
        let mut budget = MAX_HEADERS;
        let mut fields = Vec::new();
        let mut field: Option<(&str, Range<usize>)> = None;
        loop {
            let start = raw.len() - rest.len();
            let line = match header_line(&mut rest, &mut budget) {
                Some(line) => line,
                None if rest.len() >= budget => return Err(HeaderError::TooLarge),
                None => return Err(HeaderError::MissingSeparator),
            };
            if matches!(line.first(), Some(b' ' | b'\t')) {
                let (_, span) = field.as_mut().ok_or(HeaderError::OrphanContinuation)?;
                span.end = start + line.len();
                continue;
            }
            if let Some((name, span)) = field.take() {
                fields.push(HeaderField::new(String::from(name), &raw[span], false));
            }
            if line.is_empty() {
                return Ok((Self { fields }, rest));
            }
            let colon = line.iter().position(|&b| b == b':').ok_or(HeaderError::InvalidField)?;
            let name = &line[..colon];
            if name.is_empty() || !name.iter().all(u8::is_ascii_graphic) {
                return Err(HeaderError::InvalidField);
            }
            let name = str::from_utf8(name).map_err(|_| HeaderError::InvalidField)?;
            field = Some((name, start + colon + 1..start + line.len()));
        }
    }

    /// Parse a persisted blob up to a blank separator or EOF, skipping malformed
    /// fields as Android's stored-header parser does. The caller owns byte admission.
    pub fn parse_stored(raw: &[u8]) -> Result<Self, HeaderError> {
        let mut fields = Vec::new();
        let mut start = 0;
        let mut end = 0;
        for line in raw.split_inclusive(|&b| b == b'\n') {
            if without_line_ending(line).is_empty() {
                break;
            }
            if !matches!(line.first(), Some(b' ' | b'\t')) && start < end {
                if let Some(field) = stored_field(&raw[start..end]) {
                    fields.push(field);
                }
                start = end;
            }
            end += line.len();
        }
        if let Some(field) = stored_field(&raw[start..end]) {
            fields.push(field);
        }
        Ok(Self { fields })
    }

    pub fn fields(&self) -> &[HeaderField] {
        &self.fields
    }

    pub fn first(&self, name: &str) -> Option<&HeaderField> {
        self.fields.iter().find(|field| field.name.eq_ignore_ascii_case(name))
    }

    pub fn all<'a>(&'a self, name: &'a str) -> impl Iterator<Item = &'a HeaderField> + 'a {
        self.fields.iter().filter(move |field| field.name.eq_ignore_ascii_case(name))
    }
}

pub(super) fn without_line_ending(bytes: &[u8]) -> &[u8] {
    let bytes = bytes.strip_suffix(b"\n").unwrap_or(bytes);
    bytes.strip_suffix(b"\r").unwrap_or(bytes)
}

impl Headers {
    pub(super) fn from_fields(fields: Vec<HeaderField>) -> Self {
        Self { fields }
    }
}

fn stored_field(raw: &[u8]) -> Option<HeaderField> {
    header_record(without_line_ending(raw), false).map(HeaderRecord::into_field)
}

/// A completed logical field, with its final physical EOL already removed.
/// The legacy header-value view and MIME framing use different delimiters
/// when an obsolete field-name comment contains a colon.
pub(super) struct HeaderRecord<'a> {
    pub name: String,
    pub raw: &'a [u8],
    pub body: &'a [u8],
    value: &'a [u8],
}

impl HeaderRecord<'_> {
    pub(super) fn into_field(self) -> HeaderField {
        HeaderField::new(self.name, self.value, true)
    }
}

pub(super) fn header_record(raw: &[u8], allow_empty: bool) -> Option<HeaderRecord<'_>> {
    let first = raw.iter().position(|&b| b == b':')?;
    let prefix = &raw[..first];
    let (name, actual) = if !prefix.contains(&b'(') && prefix.iter().all(u8::is_ascii_graphic) {
        (String::from(str::from_utf8(prefix).ok()?), first)
    } else {
        let mut name = String::new();
        let mut scanner = FieldName::default();
        let mut colon = None;
        for (index, &byte) in raw.iter().enumerate() {
            match scanner.push(byte) {
                NameStep::Byte => name.push(char::from(byte)),
                NameStep::Delimiter => { colon = Some(index); break; }
                NameStep::Invalid => return None,
                NameStep::Ignored => {}
            }
        }
        (name, colon?)
    };
    if name.is_empty() && !allow_empty {
        return None;
    }
    Some(HeaderRecord { name, raw, body: &raw[actual + 1..], value: &raw[first + 1..] })
}

/// Name recognition without retaining bytes, so wire parsing can skip even a
/// very large malformed record while bounding scratch to the accepted budget.
#[derive(Default)]
pub(super) struct FieldName {
    depth: usize,
    escaped: bool,
    seen_name: bool,
    whitespace: bool,
    accepted: bool,
    invalid: bool,
}

enum NameStep { Byte, Delimiter, Invalid, Ignored }

impl FieldName {
    pub(super) fn feed(&mut self, byte: u8) {
        if !self.accepted && !self.invalid {
            self.push(byte);
        }
    }

    pub(super) fn accepted(&self) -> bool {
        self.accepted
    }

    fn push(&mut self, byte: u8) -> NameStep {
        if self.depth != 0 {
            if self.escaped {
                self.escaped = false;
            } else {
                match byte {
                    b'\\' => self.escaped = true,
                    b'(' => self.depth += 1,
                    b')' => self.depth -= 1,
                    _ => {}
                }
            }
            return NameStep::Ignored;
        }
        match byte {
            b':' => {
                self.accepted = true;
                NameStep::Delimiter
            }
            b' ' | b'\t' | b'\r' | b'\n' => {
                self.whitespace = self.seen_name;
                NameStep::Ignored
            }
            b'(' => {
                self.depth = 1;
                NameStep::Ignored
            }
            b if b.is_ascii_graphic() && !self.whitespace => {
                self.seen_name = true;
                NameStep::Byte
            }
            _ => {
                self.invalid = true;
                NameStep::Invalid
            }
        }
    }
}
