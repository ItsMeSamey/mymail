//! MIME attachment descriptors. Files remain opaque to this builder.
use alloc::{string::{String, ToString}, vec::Vec};
use crate::compose_presentation::AttachmentStage;
use crate::composer_session::attachments::Attachment;
use super::{BuildError, Header, MimePart, PartBody};

/// Preserve the presenter's insertion order. Inline content is emitted only in
/// the HTML related branch; regular attachments follow the main body in mixed.
/// Unlike the old builder's silent skip, incomplete inputs fail closed: callers
/// must pass the attachment readiness gate before constructing a message.
pub fn attachment_parts(attachments: &[Attachment], inline: bool) -> Result<Vec<MimePart>, BuildError> {
    let mut parts = Vec::new();
    let mut selected: Vec<&Attachment> = Vec::new();
    for attachment in attachments.iter().filter(|a| a.content_id.is_some() == inline) {
        // LinkedHashMap<CID, Attachment>: last value, first insertion slot.
        if inline {
            if let Some(slot) = selected.iter_mut().find(|a| a.content_id == attachment.content_id) {
                *slot = attachment;
                continue;
            }
        }
        selected.push(attachment);
    }
    for attachment in selected {
        if attachment.stage != AttachmentStage::Complete { return Err(BuildError::InvalidAttachment); }
        let source = attachment.file_name.as_ref().filter(|s| !s.is_empty())
            .ok_or(BuildError::InvalidAttachment)?;
        let content_type = attachment.metadata.content_type.as_deref()
            .ok_or(BuildError::InvalidAttachment)?;
        if !valid_mime_type(content_type) { return Err(BuildError::InvalidAttachment); }
        let name = attachment.metadata.name.as_deref().ok_or(BuildError::InvalidAttachment)?;
        let content_type_value = crate::mime_encode::encode_header(content_type, &[("name", name)])
            .map_err(|_| BuildError::InvalidAttachment)?;
        let disposition = if inline { "inline" } else { "attachment" };
        let size = attachment.metadata.size.map(|size| size.to_string());
        let mut parameters = Vec::from([("filename", name)]);
        if let Some(size) = size.as_deref() { parameters.push(("size", size)); }
        let disposition_value = crate::mime_encode::encode_header(disposition, &parameters)
            .map_err(|_| BuildError::InvalidAttachment)?;
        let mut headers = Vec::from([
            Header { name: String::from("Content-Type"), value: content_type_value },
            Header { name: String::from("Content-Disposition"), value: disposition_value },
        ]);
        // Message bodies must not acquire an illegal base64 transfer encoding.
        // Other multipart bodies retain the legacy 7bit/8bit distinction.
        let (major, _) = content_type.split_once('/').ok_or(BuildError::InvalidAttachment)?;
        if !major.eq_ignore_ascii_case("message") {
            let encoding = if content_type.eq_ignore_ascii_case("multipart/signed") { "7bit" }
                else if major.eq_ignore_ascii_case("multipart") { "8bit" } else { "base64" };
            headers.push(Header { name: String::from("Content-Transfer-Encoding"), value: String::from(encoding) });
        }
        if let Some(cid) = attachment.content_id.as_ref() {
            if cid.is_empty() || cid.chars().any(|c| c.is_control()) { return Err(BuildError::InvalidHeader); }
            // Content IDs already carry their wire brackets when present. Do not
            // rewrite or regenerate them; quoted HTML references those exact IDs.
            headers.push(Header { name: String::from("Content-ID"), value: cid.clone() });
        }
        parts.push(MimePart { headers, body: PartBody::Attachment { source: source.clone() } });
    }
    Ok(parts)
}

fn valid_mime_type(value: &str) -> bool {
    let Some((major, minor)) = value.split_once('/') else { return false; };
    let token = |text: &str| !text.is_empty() && text.bytes().all(|b|
        b.is_ascii_alphanumeric() || b"!#$%&'*+-.^_`|~".contains(&b));
    token(major) && token(minor)
}
