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

/// A picture's alt may replace its otherwise unavailable raster only when
/// it is a complete bounded label owned by the same safe action. This
/// check does not allocate, load a URL, or admit a remote raster.
pub fn linked_alt_is_owned(spans: &[Span], link: Option<&str>) -> bool {
    let Some(link) = link.and_then(web_url) else { return false; };
    let mut chars = 0;
    let mut meaningful = false;
    for span in spans {
        if span.link.as_deref().is_some_and(|other| other != link) {
            return false;
        }
        for c in span.text.chars() {
            chars += 1;
            if chars > 256 { return false; }
            meaningful |= !c.is_whitespace();
        }
    }
    meaningful
}
