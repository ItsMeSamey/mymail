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

    /// Trim the complete field value and remove fold line endings, preserving
    /// continuation whitespace. Encoded words are not decoded here.
    pub fn unfolded_value(&self) -> &[u8] {
        self.unfolded.as_deref().unwrap_or_else(|| &self.raw_value[self.trimmed.clone()])
    }

    /// Unfolded UTF-8 text if present; invalid UTF-8 is still available as bytes.
    pub fn text(&self) -> Option<&str> {
        str::from_utf8(self.unfolded_value()).ok()
    }

    fn new(name: &str, raw_value: &[u8]) -> Self {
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
        let unfolded = value.contains(&b'\n').then(|| {
            let mut parts = value.split(|&b| b == b'\n').peekable();
            let mut bytes = Vec::with_capacity(value.len());
            while let Some(line) = parts.next() {
                let line = if parts.peek().is_some() { line.strip_suffix(b"\r").unwrap_or(line) } else { line };
                bytes.extend_from_slice(line);
            }
            bytes
        });
        Self {
            name: String::from(name),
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
            let line = header_line(&mut rest, &mut budget).ok_or_else(|| {
                if rest.len() >= budget { HeaderError::TooLarge } else { HeaderError::MissingSeparator }
            })?;
            if matches!(line.first(), Some(b' ' | b'\t')) {
                let (_, span) = field.as_mut().ok_or(HeaderError::OrphanContinuation)?;
                span.end = start + line.len();
                continue;
            }
            if let Some((name, span)) = field.take() {
                fields.push(HeaderField::new(name, &raw[span]));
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
