//! Shared admission for passive web actions and complete linked picture labels.
//! No URL fetches, account access, or transport/cache policy in this module.
use mailcraft_html::Span;

pub fn web_url(url: &str) -> Option<&str> {
    (url.len() <= 2048
        && url.split_once("://").is_some_and(|(scheme, _)| {
            scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http")
        })
        && mailcraft_html::is_safe_url(url))
    .then_some(url)
}

/// A bounded, same-owner picture action can use its complete real alt or,
/// for an explicitly sized offered picture with no label at all, a neutral
/// action label. Do not infer the sender's intended wording or expose
/// unknown-size/tiny pixels as links. No URL is fetched by this check.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LinkedPictureLabel { Alt, Neutral }

pub const NEUTRAL_LINKED_PICTURE_LABEL: &str = "Open linked image";

pub fn linked_picture_label(spans: &[Span], link: Option<&str>, src: &str,
                            width: Option<u16>, height: Option<u16>) -> Option<LinkedPictureLabel> {
    let link = link.and_then(web_url)?;
    let mut chars = 0;
    let mut meaningful = false;
    for span in spans {
        if span.link.as_deref().is_some_and(|other| other != link) {
            return None;
        }
        for c in span.text.chars() {
            chars += 1;
            if chars > 256 { return None; }
            meaningful |= !c.is_whitespace();
        }
    }
    if meaningful {
        return Some(LinkedPictureLabel::Alt);
    }
    // Both declared dimensions must satisfy the existing MailCraft visible
    // picture contract. A blank unknown-size or tiny image is not an action.
    (width.is_some() && height.is_some() && mailcraft_html::is_offered(src, width, height))
        .then_some(LinkedPictureLabel::Neutral)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn neutral_label_requires_known_offered_geometry_and_same_safe_owner() {
        let url = "https://example.invalid/open";
        let src = "https://example.invalid/button.png";
        assert_eq!(linked_picture_label(&[], Some(url), src, Some(120), Some(40)), Some(LinkedPictureLabel::Neutral));
        assert_eq!(linked_picture_label(&[Span::linked("Actual label", url)], Some(url), src, Some(120), None), Some(LinkedPictureLabel::Alt));
        for (w,h) in [(Some(120),None),(None,None),(Some(2),Some(40)),(Some(120),Some(2))] {
            assert_eq!(linked_picture_label(&[], Some(url), src, w, h), None);
        }
        assert_eq!(linked_picture_label(&[Span::linked(" ", "https://example.invalid/other")], Some(url), src, Some(120), Some(40)), None);
        assert_eq!(linked_picture_label(&[], Some("javascript:alert(1)"), src, Some(120), Some(40)), None);
        assert_eq!(linked_picture_label(&[], None, src, Some(120), Some(40)), None);
        assert_eq!(linked_picture_label(&[], Some(url), "cid:local", Some(120), Some(40)), None);
    }
}
