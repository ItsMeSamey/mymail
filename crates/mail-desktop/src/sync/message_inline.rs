//! Capture bounded MIME transfer bytes, not decoded images. The selected
//! HTML's nearest related group is the only set of candidate siblings.
use super::{content_id, framing, inline_disposition, part_headers, Fields, InlineCidPart};
use mail_reader_document::InlineCid;

const ONE: usize = 128 * 1024;
const TOTAL: usize = 256 * 1024;

enum Found<'a> {
    Missing,
    Unavailable,
    Wire(&'a [u8], &'static str),
}

fn encoding(fields: &Fields) -> Option<&'static str> {
    let raw = fields.encoding.as_deref().unwrap_or("7bit");
    ["7bit", "8bit", "binary", "base64", "quoted-printable"]
        .into_iter().find(|enc| enc.eq_ignore_ascii_case(raw))
}

// Called only for a direct sibling whose parsed type is PNG. A filename is
// presentation metadata, never a path or identity; an attachment is not inline.
pub(super) fn possible(part: &[u8], fields: &Fields, bytes: &[u8], known_ids: bool) -> bool {
    if bytes.is_empty() || bytes.len() > ONE || !inline_disposition(fields, true) || encoding(fields).is_none() { return false; }
    let has_id = |f: &Fields| f.content_id.as_deref().and_then(content_id).is_some();
    if known_ids { has_id(fields) } else { part_headers(part, true).is_some_and(|(f, _)| has_id(&f)) }
}

pub(super) fn collect(parts: &[&[u8]], slots: Vec<InlineCid>) -> Vec<InlineCidPart> {
    let mut images = Vec::new();
    let _ = visit(parts, slots.into_iter().map(|slot| slot.cid), |cid, encoding, bytes| {
        images.push(InlineCidPart { cid, encoding: encoding.to_owned(), wire: bytes.to_vec() });
        Some(())
    });
    images
}

// Maildir copies bounded wire into its cache. IMAP borrows the same selected
// slices only while its active original stays pinned, after first paint.
pub(super) fn visit(parts: &[&[u8]], slots: impl Iterator<Item=String>,
    mut accept: impl FnMut(String, &'static str, &[u8]) -> Option<()>) -> Option<()> {
    let mut targets = Vec::new();
    for cid in slots.take(4) {
        if !targets.iter().any(|(id, _)| id == &cid) {
            targets.push((cid, Found::Missing));
        }
    }
    if targets.is_empty() { return Some(()); }
    for &part in parts {
        let Some((fields, bytes)) = part_headers(part, true) else {
            // Malformed/duplicate identity headers: uniqueness cannot be established.
            return None;
        };
        let Some(id) = fields.content_id.as_deref().and_then(content_id) else { continue };
        let Some((_, found)) = targets.iter_mut().find(|(key, _)| key == id) else { continue };
        let first = matches!(*found, Found::Missing);
        *found = Found::Unavailable;
        // Count a duplicate even when one occurrence is an attachment,
        // an unsupported type, or over budget. Never guess which one was meant.
        if !first || bytes.is_empty() || bytes.len() > ONE || !inline_disposition(&fields, true) { continue; }
        let Some(media) = fields.media.as_deref().and_then(framing::content_type) else { continue };
        if !media.kind.eq_ignore_ascii_case("image/png") { continue; }
        if let Some(enc) = encoding(&fields) {
            *found = Found::Wire(bytes, enc);
        }
    }
    let mut remaining = TOTAL;
    for (cid, found) in targets {
        if let Found::Wire(bytes, encoding) = found {
            if bytes.len() <= remaining {
                remaining -= bytes.len();
                accept(cid, encoding, bytes)?;
            }
        }
    }
    Some(())
}
