//! Materialize ordered, already-admitted stored parts without synthesizing MIME
//! or reading managed payloads. External payload handles remain opaque.
use alloc::{boxed::Box, collections::BTreeMap, string::String, vec::Vec};

use super::headers::{HeaderError, Headers};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MissingReason {
    NotFetched,
    MissingFile,
    Unavailable,
}

pub enum Payload<S> {
    Missing(MissingReason),
    Inline(Vec<u8>),
    External(S),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DataLocation {
    Missing,
    Inline,
    ManagedFile,
    Children,
}

pub struct StoredRow<S> {
    pub id: i64,
    pub root: i64,
    pub parent: i64,
    pub seq: i64,
    pub part_type: i32,
    pub raw_header: Vec<u8>,
    pub mime_type: String,
    pub decoded_size: Option<i64>,
    pub display_name: Option<String>,
    /// Stored content-transfer-encoding; absent is not rewritten.
    pub encoding: Option<String>,
    pub charset: Option<String>,
    pub boundary: Option<String>,
    pub content_id: Option<String>,
    pub server_extra: Option<String>,
    pub preamble: Option<Vec<u8>>,
    pub epilogue: Option<Vec<u8>>,
    pub payload: Payload<S>,
    pub location: DataLocation,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PartRole { Message, BodyPart }

pub struct ReceivedPart<S> {
    pub id: i64,
    pub root: i64,
    pub parent: i64,
    pub seq: i64,
    pub part_type: i32,
    pub headers: Headers,
    pub raw_header: Vec<u8>,
    /// Header-derived for nested parts; the root uses its authoritative cache.
    pub mime_type: String,
    /// Original stored column, which drives legacy body materialization.
    pub stored_mime_type: String,
    /// Only ordinary body parts expose Content-ID; message objects do not.
    pub role: PartRole,
    pub stored_content_id: Option<String>,
    pub decoded_size: Option<i64>,
    pub display_name: Option<String>,
    pub encoding: Option<String>,
    pub charset: Option<String>,
    pub content_id: Option<String>,
    pub server_extra: Option<String>,
    pub location: DataLocation,
    pub body: Body<S>,
}

pub enum Body<S> {
    Leaf(Payload<S>),
    Multipart {
        boundary: Option<String>,
        preamble: Option<Vec<u8>>,
        epilogue: Option<Vec<u8>>,
        children: Vec<ReceivedPart<S>>,
    },
    Message {
        child: Option<Box<ReceivedPart<S>>>,
        payload: Payload<S>,
    },
}

impl<S> ReceivedPart<S> {
    /// Existing LocalBodyPart displays SQL NULL size as zero; message objects
    /// have no loaded size. Only an actual -1 enables disposition size fallback.
    pub fn legacy_display_size(&self) -> i64 {
        if self.role == PartRole::Message { 0 } else { self.decoded_size.unwrap_or(0) }
    }

    pub fn children(&self) -> &[Self] {
        match &self.body {
            Body::Multipart { children, .. } => children,
            Body::Message { child: Some(child), .. } => core::slice::from_ref(child.as_ref()),
            _ => &[],
        }
    }

    pub fn at_path(&self, path: &[usize]) -> Option<&Self> {
        path.iter().try_fold(self, |part, &index| part.children().get(index))
    }

    pub fn payload(&self) -> Option<&Payload<S>> {
        match &self.body {
            Body::Leaf(payload) | Body::Message { payload, .. } => Some(payload),
            Body::Multipart { .. } => None,
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MaterializeError {
    InvalidRoot,
    InvalidId,
    UnorderedSequence,
    InvalidParent,
    UnexpectedChild,
    UnexpectedMultipartPayload,
    InvalidLocation,
    Headers(HeaderError),
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Kind {
    Leaf,
    Multipart,
    Message,
}

fn kind(mime_type: &str) -> Kind {
    let major = mime_type.split_once('/').map_or("", |(major, _)| major);
    if major.eq_ignore_ascii_case("multipart") {
        Kind::Multipart
    } else if mime_type.eq_ignore_ascii_case("message/rfc822") {
        Kind::Message
    } else {
        Kind::Leaf
    }
}

struct Pending<S> {
    row: StoredRow<S>,
    headers: Headers,
    effective_type: String,
    content_id: Option<String>,
    role: PartRole,
    kind: Kind,
    parent_index: Option<usize>,
    child_count: usize,
    children: Vec<ReceivedPart<S>>,
}

/// The storage adapter must impose its own row/depth admission budget before
/// calling this function (the reader owner currently admits depth at most 64).
/// No wire-preview byte/depth limits are imposed on existing stored payloads.
pub fn materialize<S>(
    root_id: i64,
    rows: Vec<StoredRow<S>>,
) -> Result<ReceivedPart<S>, MaterializeError> {
    if root_id <= 0 || rows.first().is_none_or(|root| root.id != root_id || root.parent != -1) {
        return Err(MaterializeError::InvalidRoot);
    }
    let mut positions = BTreeMap::new();
    let mut pending: Vec<Pending<S>> = Vec::with_capacity(rows.len());
    for row in rows {
        if row.root != root_id {
            return Err(MaterializeError::InvalidRoot);
        }
        if row.id <= 0 || positions.contains_key(&row.id) {
            return Err(MaterializeError::InvalidId);
        }
        if row.seq < 0 || pending.last().is_some_and(|prev| prev.row.seq >= row.seq) {
            return Err(MaterializeError::UnorderedSequence);
        }
        let parent_index = if pending.is_empty() {
            None
        } else {
            let index = positions.get(&row.parent).copied().ok_or(MaterializeError::InvalidParent)?;
            let parent: &mut Pending<S> = &mut pending[index];
            if parent.row.location != DataLocation::Children || parent.kind == Kind::Leaf
                || (parent.kind == Kind::Message && parent.child_count > 0) {
                return Err(MaterializeError::UnexpectedChild);
            }
            parent.child_count += 1;
            Some(index)
        };
        let consistent = matches!((&row.location, &row.payload),
            (DataLocation::Missing | DataLocation::Children, Payload::Missing(_))
            | (DataLocation::Inline, Payload::Inline(_))
            | (DataLocation::ManagedFile, Payload::External(_) | Payload::Missing(_)));
        if !consistent { return Err(MaterializeError::InvalidLocation); }
        let kind = kind(&row.mime_type);
        if row.location == DataLocation::Children && kind == Kind::Leaf { return Err(MaterializeError::InvalidLocation); }
        if kind == Kind::Multipart && !matches!(&row.payload, Payload::Missing(_)) {
            return Err(MaterializeError::UnexpectedMultipartPayload);
        }
        let headers = Headers::parse_stored(&row.raw_header).map_err(MaterializeError::Headers)?;
        let effective_type = if let Some(parent) = parent_index {
            let default = if pending[parent].row.mime_type.eq_ignore_ascii_case("multipart/digest") {
                "message/rfc822"
            } else { "text/plain" };
            headers.first("Content-Type")
                .and_then(|field| field.raw_trimmed_value().split(|&b| b == b';').next())
                .and_then(|bytes| core::str::from_utf8(bytes).ok())
                .and_then(|kind| crate::mime_structure::framing::structural_type(kind.trim_ascii()))
                .map(|media| media.kind.to_ascii_lowercase())
                .unwrap_or_else(|| String::from(default))
        } else { row.mime_type.clone() };
        let role = if parent_index.is_none_or(|parent| pending[parent].kind == Kind::Message) {
            PartRole::Message
        } else { PartRole::BodyPart };
        let content_id = if role == PartRole::BodyPart {
            headers.first("Content-ID").and_then(|field| core::str::from_utf8(field.raw_trimmed_value()).ok())
                .and_then(|raw| match (raw.find('<'), raw.rfind('>')) {
                    (Some(first), Some(last)) => raw.get(first + 1..last),
                    _ => Some(raw),
                }).map(String::from)
        } else { None };
        positions.insert(row.id, pending.len());
        pending.push(Pending { row, headers, effective_type, content_id, role, kind, parent_index, child_count: 0, children: Vec::new() });
    }

    // Parents precede their children, not necessarily in contiguous
    // subtrees. Reverse assembly needs no recursive traversal or search.
    while let Some(Pending { row, headers, effective_type, content_id, role, kind, parent_index, mut children, .. }) = pending.pop() {
        let body = match kind {
            Kind::Leaf => Body::Leaf(row.payload),
            Kind::Multipart => {
                children.reverse();
                Body::Multipart {
                    boundary: row.boundary,
                    preamble: row.preamble,
                    epilogue: row.epilogue,
                    children,
                }
            }
            Kind::Message => Body::Message {
                child: children.pop().map(Box::new),
                payload: row.payload,
            },
        };
        let part = ReceivedPart {
            id: row.id,
            root: row.root,
            parent: row.parent,
            seq: row.seq,
            part_type: row.part_type,
            headers,
            raw_header: row.raw_header,
            mime_type: effective_type,
            stored_mime_type: row.mime_type,
            stored_content_id: row.content_id,
            role,
            decoded_size: row.decoded_size,
            display_name: row.display_name,
            encoding: row.encoding,
            charset: row.charset,
            content_id,
            server_extra: row.server_extra,
            location: row.location,
            body,
        };
        match parent_index {
            Some(index) => pending[index].children.push(part),
            None => return Ok(part),
        }
    }
    Err(MaterializeError::InvalidRoot)
}

#[cfg(feature = "charset")]
impl<S> ReceivedPart<S> {
    /// Reader metadata derives from headers, not provider-facing cached names.
    pub fn attachment_info(&self) -> Result<super::attachment_info::AttachmentInfo, ()> {
        let disposition = self.headers.first("Content-Disposition").and_then(|field| field.text());
        let content_type = self.headers.first("Content-Type").and_then(|field| field.text());
        let parsed = disposition.map(crate::mime_params::native_header).transpose()?;
        let parameter = |name| parsed.as_ref().map(|header| crate::mime_params::parameter_value(header, name)).transpose().map(Option::flatten);
        let filename = parameter("filename")?;
        let name = if filename.is_none() { content_type.map(|value| crate::mime_params::decoded_parameter(value, "name")).transpose()?.flatten() } else { None };
        let size = parameter("size")?;
        Ok(super::attachment_info::AttachmentInfo::from_decoded(super::attachment_info::DecodedAttachmentPart {
            mime_type: Some(&self.mime_type),
            disposition: disposition.and_then(|value| value.split(';').next()).map(str::trim),
            disposition_filename: filename.as_deref(), content_type_name: name.as_deref(), disposition_size: size.as_deref(),
            content_id: self.headers.first("Content-ID").map(|field| field.text().unwrap_or("")),
        }, |mime_type| {
            #[cfg(feature = "mime-catalog")]
            { crate::mime_catalog::mime_extension(mime_type) }
            #[cfg(not(feature = "mime-catalog"))]
            { let _ = mime_type; None }
        }))
    }
}
