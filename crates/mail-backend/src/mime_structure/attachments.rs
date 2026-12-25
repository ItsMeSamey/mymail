//! MessageExtractor.findViewablesAndAttachments(part, null, attachments).
//! Only the MIME structure matters here; never decode the payload of a sibling.
use super::{framing, part_headers, Fields, MAX_DEPTH, MAX_PARTS};
use crate::mime_alternative::{Winners, PLAIN, HTML};

// Every leaf is visited at most once within the existing MAX_PARTS budget.
// Keep multiplicity: a later alternative can contain several other presentations.
#[derive(Default)]
struct Leaves { plain: usize, html: usize, attachments: usize }

impl Leaves {
    fn add(&mut self, other: Self, accepted: u8) {
        self.attachments += other.attachments;
        if accepted & PLAIN == 0 { self.attachments += other.plain; }
        else { self.plain += other.plain; }
        if accepted & HTML == 0 { self.attachments += other.html; }
        else { self.html += other.html; }
    }
}

pub(super) fn count(fields: &Fields, body: &[u8]) -> Option<usize> {
    let mut remaining = MAX_PARTS;
    walk(fields, body, "text/plain", false, 0, &mut remaining).map(|parts| parts.attachments)
}

// Inside one direct alternative child, summarize all its leaves in a single traversal.
// Each of plain/html is admitted only in the first direct child containing that kind.
fn walk(fields: &Fields, body: &[u8], default: &str, flat: bool, depth: usize, remaining: &mut usize) -> Option<Leaves> {
    let media = framing::structural_type(fields.media.as_deref().unwrap_or(default))?;
    let kind = media.kind;
    if kind.split_once('/')?.0.eq_ignore_ascii_case("multipart") {
        if depth >= MAX_DEPTH || fields.encoding.as_deref().is_some_and(|s|
            !["7bit", "8bit", "binary"].iter().any(|v| s.eq_ignore_ascii_case(v))) { return None; }
        let children = framing::children(body, media.boundary.as_deref()?, *remaining)?;
        *remaining = remaining.checked_sub(children.len())?;
        let alternative = !flat && kind.eq_ignore_ascii_case("multipart/alternative");
        let signed = !flat && kind.eq_ignore_ascii_case("multipart/signed");
        let default = framing::default_child_type(kind);
        let mut seen = Leaves::default();
        let mut winners = Winners::default();
        for (i, child) in children.into_iter().enumerate() {
            let (fields, bytes) = part_headers(child, false)?;
            let found = walk(&fields, bytes, default, flat || alternative, depth + 1, remaining)?;
            // The extractor consults only the signed content, not its signature.
            // Still reject broken/excessive framing instead of certifying a partial message.
            if signed && i != 0 { continue; }
            let accepted = if alternative {
                winners.next_branch();
                winners.select(u8::from(found.plain != 0) * PLAIN | u8::from(found.html != 0) * HTML)
            } else { PLAIN | HTML };
            seen.add(found, accepted);
        }
        return Some(seen);
    }
    let (attached, filename) = match fields.disposition.as_deref() {
        None => (false, false),
        Some(raw) => crate::mime_params::attachment_disposition(raw)?,
    };
    if !attached && !filename {
        if kind.eq_ignore_ascii_case("text/plain") { return Some(Leaves { plain: 1, ..Default::default() }); }
        if kind.eq_ignore_ascii_case("text/html") { return Some(Leaves { html: 1, ..Default::default() }); }
        if !flat && kind.eq_ignore_ascii_case("application/pgp") { return Some(Leaves::default()); }
    }
    if !flat {
        // Mime4j creates a nested Message for message/rfc822 (including encoded
        // bodies). The attachment-only caller never descends into an inline message;
        // a disposition filename alone does not turn that Message into an attachment.
        if kind.eq_ignore_ascii_case("message/rfc822") && !attached { return Some(Leaves::default()); }
        if kind.eq_ignore_ascii_case("application/pgp-signature") || kind.eq_ignore_ascii_case("text/rfc822-headers") {
            return Some(Leaves::default());
        }
    }
    Some(Leaves { attachments: 1, ..Default::default() })
}

#[cfg(test)]
mod tests {
    use super::super::Root;
    use alloc::{format, string::String, vec};

    fn leaf(ty: &str) -> String { format!("Content-Type: {ty}\r\n\r\npayload") }
    fn multi(ty: &str, boundary: &str, parts: &[String]) -> String {
        let mut s = format!("Content-Type: multipart/{ty};boundary={boundary}\r\n\r\n");
        for part in parts { s.push_str(&format!("--{boundary}\r\n{part}\r\n")); }
        s.push_str(&format!("--{boundary}--")); s
    }
    fn count(s: &str) -> Option<usize> { Root::complete(s.as_bytes())?.attachment_count }

    #[test]
    fn complete_roots_only_classify_attachment_counter_leaves() {
        for (ty, disp, expected) in [
            ("text/plain;name=old.txt", "inline;name=old.txt", false),
            ("text/plain;name*0*=utf-8''an;name*1*=other.txt", "inline", false),
            ("text/html", "x-custom", false),
            ("text/plain", "inline; FiLeNaMe=\"\"", true),
            ("text/plain", "attachment", true),
            ("text/plain", "inline;filename*1*=.txt;filename*0*=utf-8''report", true),
            ("text/plain", "inline;filename*1*=.txt", false),
            ("text/plain", "inline;filename*wat=report", false),
            ("application/pgp", "inline", false),
            ("application/pgp", "attachment", true),
            ("image/png", "inline", true),
            ("application/pgp-signature", "attachment", false),
            ("text/rfc822-headers", "attachment", false),
        ] {
            let raw = format!("Content-Type: {ty}\r\nContent-Disposition: {disp}\r\n\r\npayload");
            assert_eq!(count(&raw), Some(usize::from(expected)), "{ty}: {disp}");
            assert_eq!(Root::prefix(raw.as_bytes()).unwrap().attachment_count, None);
        }
    }

    #[test]
    fn alternative_admits_whole_first_subtrees_not_one_leaf_per_type() {
        let plain = leaf("text/plain");
        let html = leaf("text/html");
        let group = multi("mixed", "g", &[plain.clone(), plain.clone(), html.clone(), html.clone()]);
        assert_eq!(count(&multi("alternative", "a", &[group.clone()])), Some(0));
        for another in [plain.clone(), html.clone(), leaf("application/pgp"), leaf("application/pgp-signature"),
            leaf("text/rfc822-headers"), leaf("message/rfc822")] {
            assert_eq!(count(&multi("alternative", "a", &[group.clone(), another])), Some(1));
        }
        let signed = multi("signed", "s", &[plain, leaf("application/pgp-signature")]);
        assert_eq!(count(&signed), Some(0));
        assert_eq!(count(&multi("alternative", "a", &[signed, html])), Some(1));
    }

    #[test]
    fn counts_each_displaced_representation_not_just_its_media_type() {
        let plain = leaf("text/plain");
        let html = leaf("text/html");
        let pdf = leaf("application/pdf");
        let image = leaf("image/png");
        let first = multi("mixed", "b", &[plain.clone(), plain.clone(), html.clone(), pdf.clone()]);
        let second = multi("mixed", "c", &[plain.clone(), html.clone(), html.clone(), image.clone()]);
        let alternative = multi("alternative", "a", &[first, second, html.clone()]);
        // First group admits both plain parts and its HTML. The PDF, all four
        // parts in the second group, and the last HTML are attachments.
        assert_eq!(count(&alternative), Some(6));
        let later_plain = multi("mixed", "e", &[plain.clone(), plain.clone(), html.clone(), image.clone()]);
        assert_eq!(count(&multi("alternative", "d", &[html, later_plain])), Some(2));
        let signed = multi("signed", "s", &[image, leaf("application/pgp-signature")]);
        assert_eq!(count(&multi("mixed", "outer", &[alternative, signed, pdf.clone()])), Some(8));
        assert_eq!(count(&multi("mixed", "limit", &vec![pdf; super::MAX_PARTS])), Some(super::MAX_PARTS));
    }

    #[test]
    fn digest_default_and_encoded_nested_messages_follow_mime4j_shape() {
        let nested = "Subject: nested\r\nContent-Type: image/png\r\n\r\ndata";
        for (headers, payload) in [
            ("", nested),
            ("Content-Transfer-Encoding: base64\r\n", "U3ViamVjdDogbmVzdGVkDQoNCmJvZHk="),
            ("Content-Transfer-Encoding: quoted-printable\r\n", "Subject: nested\r\n\r\n=2E"),
        ] {
            for (disp, attachment) in [("inline; filename=x.eml", false), ("attachment", true)] {
                let part = format!("Content-Disposition: {disp}\r\n{headers}\r\n{payload}");
                assert_eq!(count(&multi("digest", "d", &[part.clone()])), Some(usize::from(attachment)));
                assert_eq!(count(&format!("Content-Type: message/rfc822\r\n{part}")), Some(usize::from(attachment)));
            }
        }
    }

    #[test]
    fn bad_framing_or_limits_never_produce_a_partial_positive_or_negative() {
        let broken = "Content-Type: multipart/mixed;boundary=b\r\n\r\n--b\r\n\r\nx";
        assert_eq!(count(&multi("mixed", "a", &[leaf("application/pdf"), broken.into()])), None);
        assert_eq!(count(&multi("mixed", "a", &[leaf("text/plain"), "bad header line\r\n\r\nx".into()])), None);
        assert_eq!(count("Subject: truncated\r\n"), None);
        assert_eq!(count(&multi("mixed", "a", &vec![leaf("image/png"); 129])), None);
        let mut nested = leaf("application/pdf");
        for i in 0..9 { nested = multi("mixed", &format!("b{i}"), &[nested]); }
        assert_eq!(count(&nested), None);
    }
}
