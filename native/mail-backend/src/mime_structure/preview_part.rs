//! Inbox text-part selection from complete wire MIME, independently of the
//! rich reader's last-alternative/HTML-first representation. Decoding and
//! visible-text projection belong to the caller.
use super::{framing, part_headers, Fields, MAX_COMPLETE, MAX_DEPTH, MAX_PARTS};

pub struct TextPart<'a> {
    pub fields: Fields,
    pub body: &'a [u8],
}

enum Choice<'a> {
    None,
    Plain(TextPart<'a>),
    Html(TextPart<'a>),
    Nested(TextPart<'a>),
}

impl<'a> Choice<'a> {
    fn part(self) -> Option<TextPart<'a>> {
        match self {
            Self::None => None,
            Self::Plain(part) | Self::Html(part) | Self::Nested(part) => Some(part),
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Container { Alternative, Mixed, Digest, Related, Signed, Report }

fn container(kind: &str) -> Option<Container> {
    use Container::*;
    let (ty, sub) = kind.split_once('/')?;
    if !ty.eq_ignore_ascii_case("multipart") { return None; }
    [
        ("alternative", Alternative), ("mixed", Mixed), ("digest", Digest),
        ("related", Related), ("signed", Signed), ("report", Report),
    ].into_iter().find_map(|(s, v)| sub.eq_ignore_ascii_case(s).then_some(v))
}

fn content_id(s: &str) -> Option<&str> {
    let id = s.trim_matches([' ', '\t']).strip_prefix('<')?.strip_suffix('>')?;
    (!id.is_empty() && id.bytes().all(|b| (33..127).contains(&b) && !matches!(b, b'<' | b'>')))
        .then_some(id)
}

/// Caller must supply the full original message (never a transport prefix).
/// Part slices borrow the input; no transfer decoding is done for siblings.
pub fn select<'a>(fields: Fields, body: &'a [u8]) -> Option<TextPart<'a>> {
    if body.len() > MAX_COMPLETE { return None; }
    let mut remaining = MAX_PARTS;
    check_unencrypted(&fields, body, "text/plain", 0, &mut remaining)?;
    remaining = MAX_PARTS;
    walk(fields, body, "text/plain", 0, &mut remaining).ok()?.part()
}

/// Match the Android MIME-level encryption gate before selecting any text.
/// Inspect the entire multipart tree, including excluded display siblings.
/// An encapsulated message is opaque, as it is not a Multipart body. Neither
/// detected encryption nor ambiguous/over-limit framing admits an excerpt.
fn check_unencrypted(fields: &Fields, body: &[u8], default: &str, depth: usize,
    remaining: &mut usize,
) -> Option<()> {
    let media = framing::structural_type(fields.media.as_deref().unwrap_or(default))?;
    let kind = media.kind;
    if ["multipart/encrypted", "application/pkcs7-mime"].iter().any(|t| kind.eq_ignore_ascii_case(t)) {
        return None;
    }
    if !kind.split_once('/')?.0.eq_ignore_ascii_case("multipart") { return Some(()); }
    if depth >= MAX_DEPTH || fields.encoding.as_deref().is_some_and(|encoding|
        !["7bit", "8bit", "binary"].iter().any(|t| encoding.eq_ignore_ascii_case(t))
    ) { return None; }
    let children = framing::children(body, media.boundary.as_deref()?, *remaining)?;
    *remaining = remaining.checked_sub(children.len())?;
    let default = framing::default_child_type(kind);
    for child in children {
        let (fields, bytes) = part_headers(child, false)?;
        check_unencrypted(&fields, bytes, default, depth + 1, remaining)?;
    }
    Some(())
}

fn walk<'a>(fields: Fields, body: &'a [u8], default: &str, depth: usize,
    remaining: &mut usize,
) -> Result<Choice<'a>, ()> {
    use Choice::{Html, Nested, Plain};
    use Container::*;

    // A wire ingestion preview must not make names, attachments, signed
    // signatures, report machine data or related resources visible.
    if let Some(raw) = fields.disposition.as_deref() {
        if !framing::disposition(raw).is_some_and(|d| !d.named && d.kind.eq_ignore_ascii_case("inline")) {
            return Ok(Choice::None);
        }
    }
    let media = framing::content_type(fields.media.as_deref().unwrap_or(default)).ok_or(())?;
    if media.named { return Ok(Choice::None); }
    let Some(kind) = container(media.kind) else {
        let plain = media.kind.eq_ignore_ascii_case("text/plain");
        let html = media.kind.eq_ignore_ascii_case("text/html");
        drop(media);
        return Ok(if plain { Plain(TextPart { fields, body }) }
            else if html { Html(TextPart { fields, body }) } else { Choice::None });
    };
    if fields.encoding.as_deref().is_some_and(|s|
        !["7bit", "8bit", "binary"].iter().any(|v| s.eq_ignore_ascii_case(v))
    ) { return Err(()); }
    if depth >= MAX_DEPTH { return Err(()); }
    let children = framing::children(body, media.boundary.as_deref().ok_or(())?, *remaining).ok_or(())?;
    *remaining = remaining.checked_sub(children.len()).ok_or(())?;
    if kind == Report && children.len() < 2 { return Ok(Choice::None); }
    let default = framing::default_child_type(media.kind);
    let start = if kind == Related { media.start.as_deref().map(|s| content_id(s).ok_or(())).transpose()? }
        else { None };
    let mut fallback = None;
    if let Some(id) = start {
        let mut found = false;
        for child in children {
            let (fields, bytes) = part_headers(child, true).ok_or(())?;
            if fields.content_id.as_deref().and_then(content_id) != Some(id) { continue; }
            if found { return Err(()); }
            found = true;
            fallback = walk(fields, bytes, default, depth + 1, remaining)?.part();
        }
    } else {
        for child in children {
            let (fields, bytes) = part_headers(child, false).ok_or(())?;
            let choice = walk(fields, bytes, default, depth + 1, remaining)?;
            match kind {
                // These containers expose only their first root (or the
                // explicit related root handled above), not any resources,
                // signatures, machine reports or returned messages.
                Related | Signed | Report => return Ok(choice.part().map_or(Choice::None, Nested)),
                // TextPartFinder skips opaque leaves and nested containers
                // without text. First matching nested or direct text wins;
                // a digest's implicit message/rfc822 member stays opaque.
                Mixed | Digest => {
                    if let Some(part) = choice.part() { return Ok(Nested(part)); }
                }
                // The first direct plain leaf wins. A later nested match
                // replaces any fallback; direct HTML only initializes it.
                Alternative => match choice {
                    Plain(part) => return Ok(Nested(part)),
                    Nested(part) => fallback = Some(part),
                    Html(part) if fallback.is_none() => fallback = Some(part),
                    _ => (),
                },
            }
        }
    }
    Ok(fallback.map_or(Choice::None, Nested))
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::{format, string::String};

    fn leaf(kind: &str, text: &str) -> String {
        format!("Content-Type: {kind}\r\n\r\n{text}")
    }

    fn multi(kind: &str, boundary: &str, parts: &[String]) -> String {
        let mut wire = format!("Content-Type: multipart/{kind}; boundary={boundary}\r\n\r\n");
        for part in parts { wire.push_str(&format!("--{boundary}\r\n{part}\r\n")); }
        wire.push_str(&format!("--{boundary}--"));
        wire
    }

    fn chosen(wire: &str) -> Option<&str> {
        let (fields, bytes) = part_headers(wire.as_bytes(), false)?;
        core::str::from_utf8(select(fields, bytes)?.body).ok()
    }

    #[test]
    fn direct_plain_wins_and_nested_candidates_replace_only_fallbacks() {
        let nested = multi("mixed", "b", &[leaf("text/plain", "nested")]);
        let second = multi("mixed", "c", &[leaf("text/html", "second")]);
        let initial = [leaf("text/html", "first"), nested, second, leaf("text/html", "last")];
        assert_eq!(chosen(&multi("alternative", "a", &initial)), Some("second"));
        let with_plain = [initial.as_slice(), &[
            leaf("text/plain", "direct"), leaf("text/plain", "other"),
        ]].concat();
        assert_eq!(chosen(&multi("alternative", "a", &with_plain)), Some("direct"));
    }

    #[test]
    fn private_or_unbounded_entities_are_not_preview_candidates() {
        let attachment = "Content-Type: text/plain\r\nContent-Disposition: attachment\r\n\r\nprivate".into();
        let public = leaf("text/html", "shown");
        assert_eq!(chosen(&multi("alternative", "a", &[attachment, public.clone()])), Some("shown"));
        for kind in ["related", "signed", "report"] {
            let opaque = leaf("application/octet-stream", "opaque");
            assert_eq!(chosen(&multi(kind, "a", &[opaque, public.clone()])), None);
        }
        let opaque = leaf("application/octet-stream", "opaque");
        assert_eq!(chosen(&multi("mixed", "a", &[opaque, public.clone()])), Some("shown"));
        let encrypted = leaf("application/pkcs7-mime", "sealed");
        assert_eq!(chosen(&multi("mixed", "a", &[public.clone(), encrypted])), None);
        let incomplete = multi("alternative", "a", &[public]);
        assert_eq!(chosen(incomplete.strip_suffix("--a--").unwrap()), None);
    }
}
