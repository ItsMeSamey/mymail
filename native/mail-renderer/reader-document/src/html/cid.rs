use super::{attr, declarations, Format, Projection};
use crate::{InlineCid, InlineStyle};
use html5ever::tokenizer::Tag;
use std::borrow::Cow;

const MAX_OCCURRENCES: usize = 4;
const MAX_ID: usize = 256;


// A decoded, case-sensitive MIME key, never an address to open.
fn id_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b".@!$%&'*+-=^_`{|}~".contains(&b)
}

fn content_id(src: &str) -> Option<Cow<'_, str>> {
    let (scheme, key) = src.split_once(':')?;
    if !scheme.eq_ignore_ascii_case("cid") || key.is_empty() || key.len() > 3 * MAX_ID {
        return None;
    }
    if !key.as_bytes().contains(&b'%') {
        return (key.len() <= MAX_ID && key.bytes().all(id_byte) && !matches!(key, "." | ".."))
            .then_some(Cow::Borrowed(key));
    }
    let mut decoded = String::with_capacity(key.len().min(MAX_ID));
    let mut bytes = key.bytes();
    while let Some(byte) = bytes.next() {
        let byte = if byte == b'%' {
            let hi = char::from(bytes.next()?).to_digit(16)?;
            let lo = char::from(bytes.next()?).to_digit(16)?;
            (hi * 16 + lo) as u8
        } else { byte };
        if decoded.len() == MAX_ID || !id_byte(byte) { return None; }
        decoded.push(char::from(byte));
    }
    (!matches!(decoded.as_str(), "." | "..")).then_some(Cow::Owned(decoded))
}

// A one-pixel border beside tall content, a percentage or an unknown CSS size
// is not evidence of a 1x1 tracking image.
fn pixels(value: &str) -> Option<f32> {
    let raw = value.trim();
    let n = raw.len();
    let raw = if n >= 2 && raw.as_bytes()[n-2..].eq_ignore_ascii_case(b"px") {
        &raw[..n-2]
    } else { raw };
    let n: f32 = raw.trim().parse().ok()?;
    (n.is_finite() && n >= 0.0).then_some(n)
}

fn tracker(tag: &Tag) -> bool {
    let mut width = (attr(tag, "width").and_then(pixels), false);
    let mut height = (attr(tag, "height").and_then(pixels), false);
    if let Some(css) = attr(tag, "style") {
        for (prop, value, important) in declarations(css) {
            let size = if prop.eq_ignore_ascii_case("width") { &mut width }
                else if prop.eq_ignore_ascii_case("height") { &mut height }
                else { continue };
            if important || !size.1 {
                // A relative or otherwise unresolved size gives no pixel
                // evidence. Don't fall back to a lower-priority pixel hint.
                *size = (pixels(value), important);
            }
        }
    }
    let (w, h) = (width.0, height.0);
    w == Some(0.0) || h == Some(0.0) || (w.is_some_and(|n| n <= 1.0) && h.is_some_and(|n| n <= 1.0))
}

impl Projection {
    pub(super) fn image(&mut self, tag: &Tag, fmt: Format) {
        let alt = attr(tag, "alt");
        let Some(cid) = attr(tag, "src").and_then(content_id) else {
            if let Some(alt) = alt { self.text(alt, fmt); }
            return;
        };
        let named = attr(tag, "aria-label").filter(|s| !s.trim().is_empty());
        if (alt.is_some_and(|s| s.trim().is_empty()) && named.is_none())
            || attr(tag, "role").is_some_and(|s| s.split_ascii_whitespace()
                .any(|r| r.eq_ignore_ascii_case("none") || r.eq_ignore_ascii_case("presentation")))
            || tracker(tag) { return; }
        let label = alt.filter(|s| !s.trim().is_empty()).or(named)
            .or_else(|| attr(tag, "title").filter(|s| !s.trim().is_empty()))
            .unwrap_or(self.image_label).trim();
        if self.witness.is_some() || self.out.inline_cids.len() == MAX_OCCURRENCES {
            self.text(label, fmt);
            return;
        }
        self.flush(fmt.ink());
        let at = self.out.text.len();
        self.run(" ", InlineStyle::default());
        self.text(label, fmt);
        if !self.over_limit {
            // Bound native accessibility's copy, not the visible/copyable caption.
            let mut label_end = self.out.text.len().min(at + 1 + 512);
            while !self.out.text.is_char_boundary(label_end) { label_end -= 1; }
            self.out.inline_cids.push(InlineCid { at, label_end, cid: cid.into_owned() });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::super::{check, project};
    use crate::{InlineStyle, ReaderDocument};

    #[test]
    fn inline_cid_slot_keeps_label_and_following_utf8_ranges() {
        let html = "<b>é<img src='CiD:A%40Shop' alt='  📩  reçu  '></b> <a href='https://shop.invalid/item'>旧</a>";
        let doc = project(html).unwrap();
        assert_eq!(doc.text, "é 📩 reçu 旧");
        let image = &doc.inline_cids[0];
        assert_eq!(image.cid, "A@Shop");
        assert_eq!(image.at, 2);
        assert_eq!(&doc.text[image.at..image.at+1], " ");
        assert_eq!(&doc.text[image.at+1..image.label_end], "📩 reçu");
        assert!(doc.runs().any(|(s, f)| s == "📩 reçu" && f.contains(InlineStyle::BOLD)));
        assert_eq!(doc.links.len(), 1);
        assert_eq!(&doc.text[doc.links[0].start..doc.links[0].end], "旧");
        assert!(doc.link_at(image.at).is_none());
        assert_eq!(check(html), Ok(()));
        assert!(ReaderDocument::from_plain("cid:A@Shop").inline_cids.is_empty());
    }

    #[test]
    fn standalone_and_bounded_duplicates_keep_readable_labels() {
        let html = "<img src='cid:logo'>";
        let only = project(html).unwrap();
        assert_eq!(only.text, " Embedded image");
        assert_eq!((only.inline_cids[0].at,only.inline_cids[0].label_end),(0,15));
        assert!(only.links.is_empty());
        assert_eq!(check(html), Ok(()));
        let localized = ReaderDocument::from_html_with_image_label(html, "Εικόνα").unwrap();
        assert_eq!(localized.text, " Εικόνα");
        assert_eq!(ReaderDocument::check_html_with_image_label(html, "Εικόνα"), Ok(()));
        let named = project("<img src='cid:X' alt='' aria-label='Boarding pass'>").unwrap();
        assert_eq!(named.text, " Boarding pass");
        assert_eq!(named.inline_cids.len(), 1);
        let html = "<img src='cid:id%2540x' title='visible'>".repeat(5);
        let doc = project(&html).unwrap();
        assert_eq!(doc.inline_cids.len(), 4);
        assert!(doc.inline_cids.iter().all(|slot| slot.cid == "id%40x"
            && &doc.text[slot.at+1..slot.label_end] == "visible"));
        assert_eq!(doc.text.matches("visible").count(), 5);
        let long = "q".repeat(256);
        assert_eq!(project(&format!("<img src='cid:{long}'>")).unwrap().inline_cids.len(), 1);
        assert!(project(&format!("<img src='cid:{long}x' alt=X>")).unwrap().inline_cids.is_empty());
        let caption = "📩é".repeat(500);
        let doc = project(&format!("<img src=cid:x alt='{caption}'>")).unwrap();
        let image = &doc.inline_cids[0];
        assert_eq!(&doc.text[1..], caption);
        assert!((508..=512).contains(&(image.label_end-1)) && doc.text.is_char_boundary(image.label_end));
    }

    #[test]
    fn only_the_winning_dimensions_can_mark_a_local_image_as_decorative() {
        for (css, shown) in [
            ("width:8px!important;width:0px", true),
            ("width:0px!important;width:8px", false),
            ("height:1px !IMPORTANT;height:8px;width:1px", false),
            ("width:1px!important;height:4px", true),
            ("width:1px!important;width:4px !important", true),
            ("width:4px;width:0px !bogus", true),
            ("width:100% !important;width:1px", true),
            ("width:0px;width: !important", false),
        ] {
            let html = format!("<img src='cid:badge' width=1 height=1 style='{css}' alt='Pass'>");
            let doc = project(&html);
            assert_eq!(doc.is_ok(), shown, "{css}");
            assert_eq!(check(&html).is_ok(), shown, "{css}");
            if let Ok(doc) = doc {
                assert_eq!(doc.text, " Pass");
                assert_eq!(doc.inline_cids.len(), 1);
                assert_eq!(doc.inline_cids[0].cid, "badge");
            }
        }
    }

    #[test]
    fn decorative_and_unusable_sources_never_get_an_offline_slot() {
        for attrs in ["alt=''", "alt='  ' title='cover'", "role=presentation aria-label=X", "role=none",
            "hidden", "aria-hidden=true", "width=1 height=1 alt=X", "width=0",
            "style='height:1px;width:1px' alt=X", "alt='' style='width:30px' title=caption"] {
            let html = format!("<img src=cid:tag {attrs}>");
            assert!(project(&html).is_err(), "{attrs}");
            assert!(check(&html).is_err(), "{attrs}");
        }
        for src in ["cid:", "cid:/a", "cid:%2f..", "cid:logo%00", "cid:%Z0", "cid:..",
            "cid:a?b", "cid:%3clogo%3e", "cid:📩", "https://x.invalid/one", "file:///tmp/a", "data:abc"] {
            let html = format!("<img src='{src}' alt='Fallback'>");
            let doc = project(&html).unwrap();
            assert_eq!(doc.text, "Fallback");
            assert!(doc.inline_cids.is_empty() && doc.links.is_empty(), "{src}");
            assert_eq!(check(&html), Ok(()));
        }
    }
}
