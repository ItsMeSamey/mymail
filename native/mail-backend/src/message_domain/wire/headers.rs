//! Lenient MIME header events with a message-wide accepted-field budget.
use alloc::{string::String, vec::Vec};

use super::{Headers, Read};
use crate::message_domain::headers::{header_record, without_line_ending, FieldName, HeaderField};

pub(super) struct Block {
    /// Accepted header records in input order, with their original spelling and
    /// physical folds after the input's optional EOL normalization. Rejected
    /// records and the blank separator are not copied.
    pub raw: Vec<u8>,
    pub headers: Headers,
    pub fields: Vec<Field>,
}

pub(super) struct Field {
    pub name: String,
    /// Bytes after the framing delimiter (not a colon inside a comment).
    /// Leading whitespace and fold line endings are still present.
    pub body: Vec<u8>,
    pub raw_len: usize,
}

#[derive(Debug)]
pub(super) enum HeaderError<E> {
    Read(E),
    Budget,
}

pub(super) fn read<E>(
    input: &mut dyn Read<Error = E>,
    remaining_bytes: &mut usize,
    remaining_fields: &mut usize,
) -> Result<Block, HeaderError<E>> {
    let mut raw = Vec::new();
    let mut headers = Vec::new();
    let mut fields = Vec::new();
    let mut record = Record::default();

    while let Some(first) = next(input)? {
        let second = if first == b'\r' { next(input)? } else { None };
        if first == b'\n' || first == b'\r' && matches!(second, None | Some(b'\n')) {
            break;
        }
        if !matches!(first, b' ' | b'\t') {
            record.finish(remaining_bytes, remaining_fields, &mut raw, &mut headers, &mut fields)?;
        }
        let limit = if *remaining_fields == 0 { 2 } else { remaining_bytes.saturating_add(2) };
        record.push(first, limit);
        if let Some(second) = second {
            record.push(second, limit);
        }
        while let Some(byte) = next(input)? {
            record.push(byte, limit);
            if byte == b'\n' {
                break;
            }
        }
    }
    record.finish(remaining_bytes, remaining_fields, &mut raw, &mut headers, &mut fields)?;
    Ok(Block { raw, headers: Headers::from_fields(headers), fields })
}

fn next<E>(input: &mut dyn Read<Error = E>) -> Result<Option<u8>, HeaderError<E>> {
    let mut byte = [0];
    match input.read(&mut byte).map_err(HeaderError::Read)? {
        0 => Ok(None),
        1 => Ok(Some(byte[0])),
        // The framing reader catches invalid read counts before this layer.
        _ => Err(HeaderError::Budget),
    }
}

#[derive(Default)]
struct Record {
    bytes: Vec<u8>,
    oversized: Option<FieldName>,
}

impl Record {
    fn push(&mut self, byte: u8, limit: usize) {
        if let Some(name) = &mut self.oversized {
            name.feed(byte);
        } else if self.bytes.len() < limit {
            self.bytes.push(byte);
        } else {
            let mut name = FieldName::default();
            for &prefix in &self.bytes {
                name.feed(prefix);
            }
            name.feed(byte);
            self.oversized = Some(name);
        }
    }

    fn finish<E>(
        &mut self,
        remaining_bytes: &mut usize,
        remaining_fields: &mut usize,
        raw: &mut Vec<u8>,
        headers: &mut Vec<HeaderField>,
        fields: &mut Vec<Field>,
    ) -> Result<(), HeaderError<E>> {
        if let Some(name) = self.oversized.take() {
            if name.accepted() {
                return Err(HeaderError::Budget);
            }
        } else {
            let record = without_line_ending(&self.bytes);
            if let Some((header, body)) = header_record(record, true) {
                let bytes = remaining_bytes.checked_sub(record.len()).ok_or(HeaderError::Budget)?;
                let count = remaining_fields.checked_sub(1).ok_or(HeaderError::Budget)?;
                *remaining_bytes = bytes;
                *remaining_fields = count;
                raw.extend_from_slice(&self.bytes);
                fields.push(Field {
                    name: String::from(header.name()),
                    body: body.into(),
                    raw_len: record.len(),
                });
                headers.push(header);
            }
        }
        self.bytes.clear();
        Ok(())
    }
}
