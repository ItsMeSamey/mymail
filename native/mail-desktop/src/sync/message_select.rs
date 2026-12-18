//! Select one inline MIME representation without retaining sibling bodies.
use super::{framing, part_headers, leaf_body, Body, Fields, InlineCidPart, MAX_TEXT};
use mail_reader_document::ReaderDocument;
#[path = "message_inline.rs"]
mod inline;

use mail_backend::mime_structure::{MAX_DEPTH, MAX_PARTS};

#[derive(Clone, Copy, PartialEq)]
enum Multipart { Alternative, Mixed, Related, Signed, Report, Digest }

fn multipart(kind: &str) -> Option<Multipart> {
    if kind.eq_ignore_ascii_case("multipart/alternative") {
        Some(Multipart::Alternative)
    } else if kind.eq_ignore_ascii_case("multipart/mixed") {
        Some(Multipart::Mixed)
    } else if kind.eq_ignore_ascii_case("multipart/digest") {
        Some(Multipart::Digest)
    } else if kind.eq_ignore_ascii_case("multipart/related") {
        Some(Multipart::Related)
    } else if kind.eq_ignore_ascii_case("multipart/signed") {
        Some(Multipart::Signed)
    } else if kind.eq_ignore_ascii_case("multipart/report") {
        Some(Multipart::Report)
    } else {
        None
    }
}

fn is_inline(fields: &Fields) -> bool {
    inline_disposition(fields, false)
}

fn inline_disposition(fields: &Fields, allow_name: bool) -> bool {
    let Some(raw) = fields.disposition.as_deref() else { return true };
    let raw = raw.trim_matches([' ', '\t']);
    raw.eq_ignore_ascii_case("inline")
        || framing::disposition(raw).is_some_and(|d| (allow_name || !d.named) && d.kind.eq_ignore_ascii_case("inline"))
}

// MIME Content-ID and the related start parameter use a bracketed message-id.
// Compare its contents exactly, not as a case-folded display name.
fn content_id(raw: &str) -> Option<&str> {
    let id = raw.trim_matches([' ', '\t']).strip_prefix('<')?.strip_suffix('>')?;
    (!id.is_empty() && id.bytes().all(|b| (33..127).contains(&b) && !matches!(b, b'<' | b'>')))
        .then_some(id)
}

const NO_SCOPE: u8 = u8::MAX;
struct Candidate<'a> { part: &'a [u8], html: bool, skip_empty: bool, scope: u8 }
struct Plan<'a> {
    remaining: usize,
    candidates: Vec<Candidate<'a>>,
    // Existing framing vectors; transferring one here does not copy its parts.
    scopes: Vec<Vec<&'a [u8]>>,
}

pub(super) fn select(fields: &Fields, data: &[u8]) -> Option<Body> {
    select_impl::<false>(fields, data, &mut Vec::new(), None, None)
}

pub(super) fn ingest(fields: &Fields, data: &[u8], images: Option<&mut Vec<InlineCidPart>>,
    reuse: Option<&mut super::Inbox<'_>>) -> Option<Body> {
    match images {
        Some(images) => select_impl::<true>(fields, data, images, None, reuse),
        None => select_impl::<false>(fields, data, &mut Vec::new(), None, reuse),
    }
}

// Return only borrowed direct siblings of the winning representation. Unlike
// Maildir import, the live reader already owns the rendered, normalized slots.
pub(super) fn with_scope<'a>(fields: &Fields, data: &'a [u8], siblings: &mut Vec<&'a [u8]>) -> Option<Body> {
    select_impl::<true>(fields, data, &mut Vec::new(), Some(siblings), None)
}

pub(super) fn visit_images(parts: &[&[u8]], slots: Vec<String>, active: &mut impl FnMut() -> bool,
                           image: &mut impl FnMut(&str, &str, &[u8])) -> Option<()> {
    inline::visit(parts, slots.into_iter(), |cid, encoding, bytes| {
        if !active() { return None; }
        image(&cid, encoding, bytes);
        Some(())
    })
}

fn select_impl<'a, const RETAIN: bool>(
    fields: &Fields, data: &'a [u8], images: &mut Vec<InlineCidPart>, mut scope: Option<&mut Vec<&'a [u8]>>,
    mut inbox: Option<&mut super::Inbox<'_>>,
) -> Option<Body> {
    let mut decode = |fields: &Fields, bytes: &[u8], ty: &framing::ContentType<'_>| {
        if let Some(entry) = inbox.as_deref_mut() {
            if entry.reuse.as_ref().is_some_and(|saved| saved.matches(fields, bytes)) {
                return entry.reuse.take().map(|saved| saved.body);
            }
        }
        leaf_body(fields, bytes, ty)
    };
    if data.len() > MAX_TEXT * 2 || !is_inline(fields) { return None; }
    let media = framing::content_type(fields.media.as_deref().unwrap_or("text/plain"))?;
    if media.named { return None; }
    // A standalone body does not construct a plan or parse its headers a second time.
    let Some(root) = multipart(media.kind) else {
        return if media.kind.eq_ignore_ascii_case("text/plain") || media.kind.eq_ignore_ascii_case("text/html") {
            decode(fields, data, &media)
        } else { None };
    };

    let mut plan = Plan { remaining: MAX_PARTS, candidates: Vec::new(), scopes: Vec::new() };
    plan.container::<RETAIN>(fields, data, &media, root, 0, true, false, NO_SCOPE).ok()?;
    let competing = plan.candidates.len() > 1;
    // Match the desktop reader: HTML is preferred over plain regardless of wire
    // order. Within each type, try the last preferred alternative first.
    for rich in [true, false] {
        for candidate in plan.candidates.iter().filter(|c| c.html == rich) {
            let (leaf, bytes) = part_headers(candidate.part, false)?;
            let ty = framing::content_type(leaf.media.as_deref().unwrap_or("text/plain"))?;
            if let Some(body) = decode(&leaf, bytes, &ty) {
                if candidate.skip_empty && match &body { Body::Plain(s) | Body::Html(s) => s.trim().is_empty() } {
                    continue;
                }
                if let Body::Html(s) = &body {
                    // A mirror stores only one leaf. Do not permanently discard the
                    // plain alternative for image-only, hidden, or over-limit HTML.
                    // Use the actual reader's bounded, inert projector only for a
                    // competing body or eligible Maildir image siblings.
                    let index = usize::from(candidate.scope);
                    if let Some(parts) = plan.scopes.get(index).filter(|p| RETAIN && scope.is_none() && !p.is_empty()) {
                        // One real projection supplies both renderability and normalized,
                        // visible references; never search markup for CID-looking strings.
                        match ReaderDocument::from_html_with_image_label(s, crate::catalog::reader_image_label()) {
                            Ok(doc) => *images = inline::collect(parts, doc.inline_cids),
                            Err(_) if competing => continue,
                            Err(_) => (),
                        }
                    } else if competing && ReaderDocument::check_html_with_image_label(
                        s, crate::catalog::reader_image_label(),
                    ).is_err() { continue; }
                    if let (Some(out), Some(parts)) = (scope.take(), plan.scopes.get_mut(index)) {
                        *out = std::mem::take(parts);
                    }
                }
                return Some(body);
            }
        }
    }
    None
}

impl<'a> Plan<'a> {
    // Unusable leaves do not prevent a plain fallback. Broken multipart framing
    // or exceeded resource limits invalidate the entire plan, never publish a
    // partial traversal. Unselected branches are checked but not decoded.
    fn container<const RETAIN: bool>(
        &mut self, fields: &Fields, data: &'a [u8], media: &framing::ContentType<'_>,
        kind: Multipart, depth: usize, wanted: bool, skip_empty: bool, inherited_scope: u8,
    ) -> Result<(), ()> {
        if fields.encoding.as_deref().is_some_and(|s|
            !["7bit", "8bit", "binary"].iter().any(|v| s.trim().eq_ignore_ascii_case(v))
        ) { return Ok(()); }
        if depth >= MAX_DEPTH { return Err(()); }
        let parts = framing::children(data, media.boundary.as_deref().ok_or(())?, self.remaining).ok_or(())?;
        self.remaining = self.remaining.checked_sub(parts.len()).ok_or(())?;
        // A report has human content followed by a machine report. No need to
        // understand the report-type or open machine data/the returned message.
        if kind == Multipart::Report && parts.len() < 2 { return Ok(()); }
        let explicit = kind == Multipart::Related && media.start.is_some();
        let start = media.start.as_deref().and_then(content_id);
        let saved = self.candidates.len();
        let mut matches = 0usize;
        let mut ambiguous = false;
        let related = RETAIN && kind == Multipart::Related;
        let scope = if related {
            // A nested related entity shadows any surrounding scope, even if
            // it has no resources. Only eligible branches need a retained list.
            if wanted && parts.len() > 1 {
                let index = u8::try_from(self.scopes.len()).map_err(|_| ())?;
                self.scopes.push(Vec::new());
                index
            } else { NO_SCOPE }
        } else { inherited_scope };
        let mut has_png = false;
        let mut body_root = 0;
        let default_child = framing::default_child_type(media.kind);
        // Only the first entity supplies signed content or a report's human
        // explanation. Frame/count all direct parts, never select a later one.
        let visible = if matches!(kind, Multipart::Signed | Multipart::Report) { 1 } else { parts.len() };
        for offset in 0..visible {
            let index = if kind == Multipart::Alternative { parts.len() - 1 - offset } else { offset };
            let part = parts[index];
            let Some((child, bytes)) = part_headers(part, explicit) else {
                // Cannot establish uniqueness of a named root from incomplete headers.
                ambiguous |= explicit;
                continue;
            };
            // An attachment before the outer body is not a body candidate.
            // A digest member is a separate message even without disposition
            // or Content-Type. Never quote its headers or text as the cover.
            if index == body_root && matches!(kind, Multipart::Mixed | Multipart::Digest)
                && child.disposition.as_deref().and_then(framing::disposition)
                    .is_some_and(|d| d.kind.eq_ignore_ascii_case("attachment"))
            {
                body_root += 1;
                continue;
            }
            let eligible = if explicit {
                let cid = child.content_id.as_deref().and_then(content_id);
                let matched = start.is_some() && start == cid;
                if matched { matches += 1; }
                matched && matches == 1
            } else {
                kind == Multipart::Alternative || index == body_root
            };
            let body_inline = is_inline(&child);
            let image_candidate = related && scope != NO_SCOPE && !eligible && !has_png;
            let digest_root = kind == Multipart::Digest && index == body_root;
            if !body_inline && !image_candidate && !digest_root { continue; }
            let raw = child.media.as_deref().unwrap_or(default_child);
            let Some(ty) = framing::content_type(raw) else {
                if body_inline && multipart(raw.split(';').next().unwrap_or(raw).trim()).is_some() { return Err(()); }
                continue;
            };
            if digest_root && ty.kind.eq_ignore_ascii_case("message/rfc822") {
                body_root += 1;
                continue;
            }
            // A directly referenced image may have a presentation filename.
            // That does not make a named part eligible as a message body.
            if image_candidate && ty.kind.eq_ignore_ascii_case("image/png") {
                has_png = inline::possible(part, &child, bytes, explicit);
            }
            if !body_inline || ty.named { continue; }
            let selectable = wanted && eligible;
            let ignore_empty = skip_empty || matches!(kind, Multipart::Alternative | Multipart::Report);
            if let Some(nested) = multipart(ty.kind) {
                self.container::<RETAIN>(&child, bytes, &ty, nested, depth + 1, selectable, ignore_empty, scope)?;
            } else if selectable {
                let html = ty.kind.eq_ignore_ascii_case("text/html");
                if html || ty.kind.eq_ignore_ascii_case("text/plain") {
                    self.candidates.push(Candidate { part, html, skip_empty: ignore_empty, scope });
                }
            }
        }
        if explicit && (ambiguous || matches != 1) {
            self.candidates.truncate(saved);
        } else if has_png && scope != NO_SCOPE {
            self.scopes[usize::from(scope)] = parts;
        }
        Ok(())
    }
}
