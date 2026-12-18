//! Streaming received MIME. Parser-local IDs never grant storage authority.
//! Leaves stream to the caller factory without a whole-message body buffer.
//! Legacy quoted-printable decoding retains an undecided whitespace run until
//! its line ending; memory is proportional to that run, not strictly constant.
//! BodyFactory owns staging cleanup, including every finished handle on abort.
use alloc::{string::String, vec::Vec};
use super::Headers;
mod input;
mod boundary;
mod headers;
mod descriptor;
mod parser;
mod size;
mod transfer;
mod memory;
#[cfg(test)]
mod tests;
pub use memory::{MemoryFactory, MemoryError, Slice};
pub use parser::parse;
pub use size::{copy_decoded, decoded_size};

pub trait Read {
    type Error;
    /// Zero means EOF for a nonempty destination; short positive reads are allowed.
    fn read(&mut self, output: &mut [u8]) -> Result<usize, Self::Error>;
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Segment { Leaf, Preamble, Epilogue }
pub struct BodyInfo<'a> { pub part: PartId, pub segment: Segment, pub media_type: &'a str, pub encoding: &'a str }
/// One parse transaction, at most one active writer. Abort reclaims every staged
/// body, including finished handles. Commit transfers handle ownership, but never
/// authorizes store adoption or closes/deletes the caller's source stream.
pub trait BodyFactory {
    type Body;
    type Error;
    /// Failure must be atomic: do not leave a newly admitted transaction.
    fn begin_message(&mut self) -> Result<(), Self::Error>;
    /// Pull-oriented host factories may consume a leaf synchronously instead
    /// of the begin/write/finish callbacks. None must consume nothing. The
    /// borrowed reader cannot outlive this call; errors abort the transaction.
    fn pull_leaf<E>(&mut self, _info: BodyInfo<'_>, _input: &mut dyn Read<Error = E>)
        -> Option<Result<Self::Body, Self::Error>> where Self: Sized { None }
    /// Limit one recursive quoted-printable undecided whitespace run.
    /// Existing non-host callers retain their byte-for-byte legacy behavior.
    fn pending_space_limit(&self) -> usize { usize::MAX }
    fn begin_body(&mut self, info: BodyInfo<'_>) -> Result<(), Self::Error>;
    fn write_body(&mut self, bytes: &[u8]) -> Result<(), Self::Error>;
    fn finish_body(&mut self) -> Result<Self::Body, Self::Error>;
    fn commit_message(&mut self) -> Result<(), Self::Error>;
    fn abort_message(&mut self);
    /// Delete a finished but unreferenced body within this transaction.
    fn discard_body(&mut self, body: Self::Body) -> Result<(), Self::Error>;
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PartId(pub usize);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Recursion { Recurse, OpaqueMessages, ExceptAttachedMessages }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Config {
    pub recursion: Recursion,
    /// Legacy EOLConvertingInputStream canonicalizes bare CR/LF globally.
    pub normalize_eol: bool,
    pub max_depth: usize,
    /// Includes the root; the legacy discovered-parts cap is 512 excluding root.
    pub max_parts: usize,
    pub max_header_bytes: usize,
    pub max_fields: usize,
}
impl Default for Config {
    fn default() -> Self { Self { recursion: Recursion::Recurse, normalize_eol: true,
        max_depth: 64, max_parts: 513, max_header_bytes: 1024 * 1024, max_fields: 16_384 } }
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Descriptor {
    pub media_type: String,
    pub encoding: String,
    pub boundary: Option<String>,
    pub charset: Option<String>,
    /// Decrypted profile's sticky explicit message/rfc822 plus attachment fields.
    pub attached: bool,
}
pub enum Body<B> {
    Missing,
    Leaf(B),
    Multipart { boundary: String, preamble: Option<B>, epilogue: Option<B>, children: Vec<PartId> },
    Message(PartId),
}
pub struct Part<B> {
    pub parent: Option<PartId>,
    pub raw_header: Vec<u8>,
    pub headers: Headers,
    pub descriptor: Descriptor,
    pub body: Body<B>,
}
impl<B> Part<B> {
    /// Accepted fields in wire order, pairing the parser's canonical name
    /// with *all* original bytes except the terminating physical EOL. A
    /// first colon in an obsolete name comment is part of that raw record.
    pub fn visit_raw_fields(&self, field: impl FnMut(&str, &[u8]) -> Result<(), ()>) -> Result<(), ()> {
        self.headers.visit_records(&self.raw_header, field)
    }
}

/// Parse a stored SQLite BLOB without reassembling accepted field bytes. The
/// host can decode each original span with its existing platform UTF-8 policy.
/// No partial plan is returned after either old framing budget is exceeded.
pub fn stored_header_spans(raw: &[u8]) -> Result<Vec<(String, core::ops::Range<usize>)>, ()> {
    let mut output = Vec::new();
    scan_stored_spans(raw, |name, span| {
        output.try_reserve(1).map_err(|_| ())?;
        output.push((name, span));
        Ok(())
    })?;
    Ok(output)
}

/// Stored source listing keeps every accepted field in physical order.
pub fn stored_value_spans(raw: &[u8]) -> Result<Vec<(String, core::ops::Range<usize>)>, ()> {
    let mut output = Vec::new();
    scan_stored_spans(raw, |name, span| {
        output.try_reserve(1).map_err(|_| ())?;
        output.push((name, legacy_value(raw, span)?));
        Ok(())
    })?;
    Ok(output)
}

const DETAIL_NAMES: [&str; 7] = ["Date", "From", "Sender", "Reply-To", "To", "Cc", "Bcc"];
pub const STORED_DETAIL_FIELDS: usize = DETAIL_NAMES.len();

/// First accepted record for each details field. Output order remains physical
/// for decoding, with explicit destination slots; duplicates never emit.
/// The scanner still validates the rest of the block before returning.
pub fn stored_detail_spans(
    raw: &[u8],
) -> Result<[Option<(usize, core::ops::Range<usize>)>; STORED_DETAIL_FIELDS], ()> {
    let mut output = core::array::from_fn(|_| None);
    let mut count = 0;
    let mut seen = 0u8;
    scan_stored_spans(raw, |name, span| {
        let Some(slot) = DETAIL_NAMES.iter().position(|key| name.eq_ignore_ascii_case(key)) else {
            return Ok(());
        };
        let flag = 1u8 << slot;
        if seen & flag == 0 {
            *output.get_mut(count).ok_or(())? = Some((slot, legacy_value(raw, span)?));
            seen |= flag;
            count += 1;
        }
        Ok(())
    })?;
    Ok(output)
}

fn legacy_value(raw: &[u8], span: core::ops::Range<usize>) -> Result<core::ops::Range<usize>, ()> {
    // RawField.value used the first colon, including in obsolete comments.
    // Android still applies its exact UTF-8 replacement and Unicode trim.
    let colon = raw.get(span.clone()).ok_or(())?.iter().position(|&byte| byte == b':').ok_or(())?;
    Ok(span.start + colon + 1..span.end)
}

/// Local envelope rethreading deliberately keeps the last physical field of
/// each kind. Incoming message threading uses its own existing first-header
/// behavior; neither operation borrows the other's choice.
pub fn stored_thread_spans(raw: &[u8]) -> Result<[Option<core::ops::Range<usize>>; 2], ()> {
    let mut result = [None, None];
    scan_stored_spans(raw, |name, span| {
        if name.eq_ignore_ascii_case("In-Reply-To") { result[0] = Some(span); }
        else if name.eq_ignore_ascii_case("References") { result[1] = Some(span); }
        Ok(())
    })?;
    Ok(result)
}

fn scan_stored_spans(raw: &[u8],
    mut publish: impl FnMut(String, core::ops::Range<usize>) -> Result<(), ()>,
) -> Result<(), ()> {
    use super::headers::{header_record, without_line_ending, FieldName};
    let limits = Config::default();
    let (mut bytes, mut fields) = (limits.max_header_bytes, limits.max_fields);
    let mut admit = |start: usize, end: usize| -> Result<(), ()> {
        let physical = &raw[start..end];
        let limit = if fields == 0 { 2 } else { bytes.saturating_add(2) };
        if physical.len() > limit {
            // Same bounded-name probe as the streaming scanner. Oversized
            // malformed fields are skipped, never charged as accepted mail.
            let mut name = FieldName::default();
            for &byte in physical { name.feed(byte); }
            return if name.accepted() { Err(()) } else { Ok(()) };
        }
        let record = without_line_ending(physical);
        if let Some(record) = header_record(record, true) {
            bytes = bytes.checked_sub(record.raw.len()).ok_or(())?;
            fields = fields.checked_sub(1).ok_or(())?;
            publish(record.name, start..start + record.raw.len())?;
        }
        Ok(())
    };
    let (mut start, mut end) = (0, 0);
    for line in raw.split_inclusive(|&byte| byte == b'\n') {
        if without_line_ending(line).is_empty() { break; }
        if !matches!(line[0], b' ' | b'\t') {
            admit(start, end)?;
            start = end;
        }
        end += line.len();
    }
    admit(start, end)
}

/// Streaming comparison oracle for the direct stored BLOB path. Receive MIME
/// still shares the original field grammar and budgets via its ordinary parser.
#[cfg(test)]
pub fn visit_stored_headers<R: Read + ?Sized>(
    source: &mut R, mut field: impl FnMut(&str, &[u8]) -> Result<(), ()>,
) -> Result<(), ()> {
    let mut input = input::Buffered::new(source).map_err(|_| ())?;
    let mut limits = Config::default();
    // Do not publish until the complete block has passed admission. This
    // collector needs neither unfolded values nor MIME descriptor bodies.
    let mut bytes = Vec::new();
    let mut records = Vec::new();
    headers::scan(&mut input, &mut limits.max_header_bytes, &mut limits.max_fields, |_, record| {
        bytes.extend_from_slice(record.raw);
        records.push((record.name, bytes.len()));
    }).map_err(|_| ())?;
    let mut start = 0;
    for (name, end) in records {
        field(&name, &bytes[start..end])?;
        start = end;
    }
    Ok(())
}

impl Headers {
    fn visit_records(&self, mut rest: &[u8], mut field: impl FnMut(&str, &[u8]) -> Result<(), ()>) -> Result<(), ()> {
        for parsed in self.fields() {
            // raw_value starts at the first colon even when the structural
            // delimiter was later, and includes every folded line.
            let first = rest.iter().position(|&b| b == b':').ok_or(())?;
            let length = (first + 1).checked_add(parsed.raw_value().len()).ok_or(())?;
            let (record, end) = rest.split_at_checked(length).ok_or(())?;
            field(parsed.name(), record)?;
            let end = end.strip_prefix(b"\r").unwrap_or(end);
            rest = end.strip_prefix(b"\n").unwrap_or(end);
        }
        if rest.is_empty() { Ok(()) } else { Err(()) }
    }
}
pub struct Message<B> {
    pub parts: Vec<Part<B>>,
    /// MIME framing evidence only; transport completeness remains caller-owned.
    pub framing_complete: bool,
}
#[derive(Debug, Eq, PartialEq)]
pub enum Error<R, F> { Read(R), Factory(F), InvalidReadCount, HeaderBudget, PartBudget, DepthBudget, InvalidState, Resource }
