// MessageExtractor checks this particular legacy declaration in the first 256
// transfer-decoded bytes of HTML without a MIME charset. Not an HTML5 sniff:
// other attributes, shorthand meta tags and the rest of the document are not input.
pub const PREFIX: usize = 256;

pub fn label(bytes: &[u8]) -> Option<&[u8]> {
    fn after<'a>(s: &'a [u8], token: &[u8]) -> Option<&'a [u8]> {
        let (prefix, rest) = s.split_at_checked(token.len())?;
        prefix.eq_ignore_ascii_case(token).then_some(rest)
    }
    let mut head = &bytes[..bytes.len().min(PREFIX)];
    while let Some(i) = head.iter().position(|&b| b == b'<') {
        head = &head[i + 1..];
        let Some(rest) = after(head, b"meta http-equiv=") else { continue };
        let rest = rest.strip_prefix(b"\"").unwrap_or(rest);
        let Some(rest) = after(rest, b"content-type") else { continue };
        let rest = rest.strip_prefix(b"\"").unwrap_or(rest);
        let Some(rest) = after(rest, b" content=\"text/html; charset=") else { continue };
        let line = rest.split(|b| matches!(*b, b'\r' | b'\n')).next()?;
        // The Java capture is nonempty, even when the first two bytes are a terminator.
        let Some(end) = line.get(1..).and_then(|s| s.windows(2).position(|w| w == b"\">"))
            else { continue };
        return Some(&line[..=end]);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_complete_hint_inside_the_prefix_counts() {
        let tag = br#"<MeTa http-equiv="Content-Type" content="text/html; charset=cp932">"#;
        let mut bytes = [b' '; PREFIX + 1];
        bytes[PREFIX - tag.len()..PREFIX].copy_from_slice(tag);
        assert_eq!(label(&bytes), Some(&b"cp932"[..]));
        bytes.rotate_right(1);
        assert_eq!(label(&bytes), None);
        assert_eq!(label(b"<meta charset=utf-8>"), None);
        assert_eq!(label(b"<meta http-equiv=Content-Type content=\"text/html; charset=u\ntf-8\">"), None);
    }
}
