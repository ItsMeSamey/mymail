//! One admission grammar shared by the compact renderer and reader preflight.
pub(crate) fn keep_element(tag: &str) -> bool {
    !matches!(tag, "script" | "template" | "link" | "meta" | "base" | "title" |
        "form" | "input" | "button" | "textarea" | "select" | "option" | "optgroup" |
        "fieldset" | "legend" | "datalist" | "label" | "output" | "keygen" | "iframe" |
        "frame" | "frameset" | "fencedframe" | "portal" | "object" | "embed" | "applet" |
        "canvas" | "audio" | "video" | "source" | "track")
}

pub(crate) fn row_span(value: &str, limit: usize) -> usize {
    let trimmed = value.trim_matches(|ch| ch <= ' ');
    let digits = trimmed.strip_prefix('+').unwrap_or(trimmed);
    let mut span = None;
    for digit in digits.bytes().take_while(u8::is_ascii_digit) {
        let next = span.unwrap_or(0usize).saturating_mul(10).saturating_add(usize::from(digit - b'0'));
        if next >= limit { return limit; }
        span = Some(next);
    }
    span.unwrap_or(1)
}
