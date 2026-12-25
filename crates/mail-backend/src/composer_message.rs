//! Pure outgoing/draft MIME assembly. No file, account, send or crypto effects.
use alloc::{string::{String, ToString}, vec, vec::Vec};
use crate::compose_envelope::ComposeFormat;
pub mod attachments;
pub use crate::compose_body as body;
pub mod conversion;
pub use crate::draft_identity;
pub mod headers;
pub mod serialize;
pub mod session;
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Header { pub name: String, pub value: String }
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MimePart { pub headers: Vec<Header>, pub body: PartBody }
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum PartBody {
    Text(String),
    /// Opaque source retained by the owner until serialization completes.
    Attachment { source: String },
    Multipart { boundary: String, parts: Vec<MimePart> },
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum BuildError { InvalidHeader, InvalidBoundary, MissingBoundary, InvalidAttachment, MissingHtml, MissingDraftMetadata, UnsupportedCrypto }
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct BuiltMessage { pub headers: Vec<Header>, pub body: MimePart, pub is_draft: bool, pub pgp_inline_draft: bool }
/// Generated externally; boundaries used by one tree must be distinct.
#[derive(Default)]
pub struct Boundaries { pub alternative: Option<String>, pub related: Option<String>, pub mixed: Option<String> }
pub struct BuildInput {
    pub headers: Vec<Header>, pub format: ComposeFormat,
    pub plain: String, pub html: Option<String>,
    pub attachments: Vec<MimePart>, pub inline_attachments: Vec<MimePart>,
    pub boundaries: Boundaries, pub is_draft: bool, pub pgp_inline: bool,
    /// Authoritative provider requirement, independent of the inline draft flag.
    pub crypto_required: bool,
    pub draft_identity_header: Option<String>,
}
/// A provider request is not a successful encryption/signing result. The owner
/// must not queue this cleartext tree as the provider's final output.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CryptoRequest { pub message: BuiltMessage, pub opaque_policy: String }

pub fn build(input: BuildInput) -> Result<BuiltMessage, BuildError> {
    if input.crypto_required { return Err(BuildError::UnsupportedCrypto); }
    assemble(input)
}
pub fn prepare_crypto(input: BuildInput, opaque_policy: String) -> Result<CryptoRequest, BuildError> {
    if !input.crypto_required || opaque_policy.is_empty() { return Err(BuildError::UnsupportedCrypto); }
    Ok(CryptoRequest { message: assemble(input)?, opaque_policy })
}
fn assemble(mut input: BuildInput) -> Result<BuiltMessage, BuildError> {
    validate_headers(&input.headers)?;
    for part in input.attachments.iter().chain(input.inline_attachments.iter()) { validate_part(part)?; }
    let mut used = Vec::new();
    let plain = text_part("text/plain", input.plain);
    let tree = body::MimeTree::new(input.format == ComposeFormat::Html,
        !input.attachments.is_empty(), !input.inline_attachments.is_empty());
    let mut body = if tree.alternative {
        let html = text_part("text/html", input.html.take().ok_or(BuildError::MissingHtml)?);
        let html = if tree.related {
            let mut parts = Vec::with_capacity(input.inline_attachments.len() + 1);
            parts.push(html); parts.append(&mut input.inline_attachments);
            multipart("related", input.boundaries.related.take(), parts, &mut used)?
        } else { html };
        multipart("alternative", input.boundaries.alternative.take(), vec![plain, html], &mut used)?
    } else { plain };
    if tree.mixed {
        let mut parts = Vec::with_capacity(input.attachments.len() + 1);
        parts.push(body); parts.append(&mut input.attachments);
        body = multipart("mixed", input.boundaries.mixed.take(), parts, &mut used)?;
    }
    if input.is_draft {
        let header = Header { name: "X-K9mail-Identity".to_string(),
            value: input.draft_identity_header.ok_or(BuildError::MissingDraftMetadata)? };
        validate_header(&header)?;
        input.headers.push(header);
    }
    if !input.headers.iter().any(|h| h.name.eq_ignore_ascii_case("MIME-Version")) {
        input.headers.push(Header { name: "MIME-Version".to_string(), value: "1.0".to_string() });
    }
    Ok(BuiltMessage { headers: input.headers, body, is_draft: input.is_draft,
        pgp_inline_draft: input.is_draft && input.pgp_inline })
}
fn text_part(content_type: &str, text: String) -> MimePart {
    MimePart { headers: vec![
        Header { name: "Content-Type".to_string(), value: alloc::format!("{content_type}; charset=utf-8") },
        Header { name: "Content-Transfer-Encoding".to_string(), value: "quoted-printable".to_string() },
    ], body: PartBody::Text(text) }
}
fn multipart(subtype: &str, boundary: Option<String>, parts: Vec<MimePart>, used: &mut Vec<String>) -> Result<MimePart, BuildError> {
    let boundary = boundary.ok_or(BuildError::MissingBoundary)?;
    if !valid_boundary(&boundary) || used.contains(&boundary) { return Err(BuildError::InvalidBoundary); }
    used.push(boundary.clone());
    let value = alloc::format!("multipart/{subtype}; boundary=\"{boundary}\"");
    Ok(MimePart { headers: vec![Header { name: "Content-Type".to_string(), value },
        Header { name: "Content-Transfer-Encoding".to_string(), value: "7bit".to_string() }],
        body: PartBody::Multipart { boundary, parts } })
}
fn valid_boundary(boundary: &str) -> bool {
    !boundary.is_empty() && boundary.len() <= 70 && !boundary.ends_with(' ') &&
        boundary.bytes().all(|b| b.is_ascii_alphanumeric() || b"'()+_,-./:=? ".contains(&b))
}
fn validate_part(part: &MimePart) -> Result<(), BuildError> {
    validate_headers(&part.headers)?;
    match &part.body {
        PartBody::Attachment { source } if source.is_empty() => Err(BuildError::InvalidAttachment),
        PartBody::Multipart { boundary, parts } => {
            if !valid_boundary(boundary) { return Err(BuildError::InvalidBoundary); }
            for child in parts { validate_part(child)?; }
            Ok(())
        }
        _ => Ok(()),
    }
}
pub fn validate_headers(headers: &[Header]) -> Result<(), BuildError> {
    for header in headers { validate_header(header)?; }
    Ok(())
}
fn validate_header(header: &Header) -> Result<(), BuildError> {
    if header.name.is_empty() || !header.name.bytes().all(|b| (33..=126).contains(&b) && b != b':') { return Err(BuildError::InvalidHeader); }
    let bytes = header.value.as_bytes();
    let mut cursor = 0;
    while cursor < bytes.len() {
        match bytes[cursor] {
            b'\r' if bytes.get(cursor + 1) == Some(&b'\n') && matches!(bytes.get(cursor + 2), Some(b' ' | b'\t')) => cursor += 2,
            b'\r' | b'\n' | 0 => return Err(BuildError::InvalidHeader),
            _ => {},
        }
        cursor += 1;
    }
    Ok(())
}
