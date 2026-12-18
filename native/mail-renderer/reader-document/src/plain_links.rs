//! Literal URI ranges for decoded plain mail. Do not infer a destination
//! from a name, a bare mailbox, HTML-looking text, or a truncated token.
use super::{html, InlineStyle, ReaderDocument, ReaderLink, TextSpan};

pub(super) fn find(text: &str) -> Vec<ReaderLink> {
    let mut links = Vec::new();
    let mut bytes_left = html::MAX_HREF_BYTES;
    let mut offset = 0;
    let bytes = text.as_bytes();
    while let Some(colon) = text[offset..].find(':').map(|n| offset + n) {
        offset = colon + 1;
        let Some(start) = ["http", "https", "mailto"].into_iter().find_map(|scheme| {
            let i = colon.checked_sub(scheme.len())?;
            bytes[i..colon].eq_ignore_ascii_case(scheme.as_bytes()).then_some(i)
        }) else { continue };
        let before = start.checked_sub(1).map(|i| bytes[i]);
        if before.is_some_and(|c| !c.is_ascii_whitespace() && !matches!(c, b'(' | b'<')) { continue; }

        let rest = &text[offset..];
        let end = offset + rest.find(|c: char| c.is_whitespace() || matches!(c, '<' | '>' | '"')).unwrap_or(rest.len());
        offset = end;
        let raw = &text[start..end];
        let target = if bytes[start].eq_ignore_ascii_case(&b'm') {
            html::mailto_target(raw).filter(|v| v.len() > 7 && uri_tail(&v[7..]))
        } else {
            let after = text[end..].chars().next();
            let candidate = trim_web(raw, before == Some(b'('), after);
            html::web_target(candidate).filter(|v| web_literal(v))
        };
        if let Some(target) = target.filter(|s| s.len() <= bytes_left) {
            bytes_left -= target.len();
            links.push(ReaderLink { start, end: start + target.len(), target: target.to_owned() });
            if links.len() == html::MAX_LINKS || bytes_left == 0 { break; }
        }
    }
    links
}

// Both inputs are sorted and internally disjoint. A link may intersect a
// styled range; overlapping native spans would cause the second to be skipped.
pub(super) fn underlined(mut base: &[TextSpan], mut links: &[ReaderLink]) -> Option<Vec<TextSpan>> {
    let mut spans: Vec<TextSpan> = Vec::new();
    let mut pos = 0;
    while !base.is_empty() || !links.is_empty() {
        let mut end = usize::MAX;
        let mut style = InlineStyle::default();
        if let Some(s) = base.first() {
            if pos < s.start { end = s.start; } else { end = s.end; style = s.style; }
        }
        if let Some(l) = links.first() {
            if pos < l.start { end = end.min(l.start); }
            else { end = end.min(l.end); style |= InlineStyle::UNDERLINE; }
        }
        if end <= pos { return None; }
        if !style.is_empty() {
            if let Some(last) = spans.last_mut().filter(|s| s.end == pos && s.style == style) {
                last.end = end;
            } else {
                if spans.len() == ReaderDocument::MAX_SPANS { return None; }
                spans.try_reserve(1).ok()?;
                spans.push(TextSpan { start: pos, end, style });
            }
        }
        pos = end;
        if base.first().is_some_and(|s| s.end == end) { base = &base[1..]; }
        if links.first().is_some_and(|l| l.end == end) { links = &links[1..]; }
    }
    Some(spans)
}

// Android retains punctuation immediately before '>' but not a sentence's
// terminal period or the closing parenthesis introduced before the scheme.
fn trim_web(raw: &str, parenthesized: bool, after: Option<char>) -> &str {
    let mut end = raw.len();
    while let Some(&last) = raw.as_bytes()[..end].last() {
        if parenthesized && last == b')' { end -= 1; break; }
        if end == raw.len() && after == Some('>') { break; }
        if matches!(last, b',' | b';' | b':' | b'\'') ||
            (end == raw.len() && matches!(last, b'.' | b'?' | b'!') && after.is_none_or(char::is_whitespace)) {
            end -= 1;
        } else { break; }
    }
    &raw[..end]
}

fn web_literal(raw: &str) -> bool {
    let Some((_, rest)) = raw.split_once("://") else { return false };
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..end];
    // web_target checks bracketed IPv6, the port and disallows userinfo.
    if !authority.starts_with('[') {
        let host = authority.split(':').next().unwrap_or("");
        if !host.split('.').all(|label| {
            let b = label.as_bytes();
            b.first().is_some_and(u8::is_ascii_alphanumeric) && b.last().is_some_and(u8::is_ascii_alphanumeric) &&
                b.iter().all(|v| v.is_ascii_alphanumeric() || *v == b'-')
        }) { return false; }
    }
    uri_tail(&rest[end..])
}

// The text matcher admits ASCII URI spelling, including percent-encoded
// Unicode. Reject a malformed token in full rather than link its prefix.
fn uri_tail(s: &str) -> bool {
    let mut bytes = s.bytes();
    let mut fragment = false;
    while let Some(c) = bytes.next() {
        match c {
            b'%' if (0..2).all(|_| bytes.next().is_some_and(|v| v.is_ascii_hexdigit())) => {}
            b'#' if !fragment => fragment = true,
            c if c.is_ascii_alphanumeric() || b"-._~!$&'()*+,;=:@/?".contains(&c) => {}
            _ => return false,
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_literal_ranges_after_normalization_without_consuming_the_surrounding_text() {
        let s = "票💌\r\n(HTTP://mail.example.invalid:42/p(a)). <https://example.invalid/end.>\n\
                 mailto:A%2Btag@example.invalid?subject=Local%20draft";
        let doc = ReaderDocument::from_plain_body(s.into());
        assert_eq!(doc.text, s.replace("\r\n", "\n"));
        let expected = ["HTTP://mail.example.invalid:42/p(a)", "https://example.invalid/end.",
                        "mailto:A%2Btag@example.invalid?subject=Local%20draft"];
        assert_eq!(doc.links.len(), expected.len());
        for (i, target) in expected.into_iter().enumerate() {
            let link = &doc.links[i];
            assert_eq!(link.target, target);
            assert_eq!(&doc.text[link.start..link.end], target);
            assert_eq!(doc.link_index_at(link.end - 1), Some(i));
            assert_eq!(doc.link_index_at(link.end), None);
        }
        assert!(ReaderDocument::from_plain(s).links.is_empty(), "status/control text is inert");
        assert!(ReaderDocument::from_html("<b>https://example.invalid</b>").unwrap().links.is_empty());
    }

    #[test]
    fn link_ink_respects_unicode_quote_boundaries_and_excludes_punctuation() {
        let text = "> 💌 https://x.invalid/p.\nhttps://y.invalid";
        let quote_end = text.find('\n').unwrap() + 1;
        let mut doc = ReaderDocument::from_plain(text);
        doc.spans.push(TextSpan { start: 0, end: quote_end, style: InlineStyle::QUOTE });
        let doc = doc.with_plain_links();
        assert_eq!(doc.runs().collect::<Vec<_>>(), [
            ("> 💌 ", InlineStyle::QUOTE),
            ("https://x.invalid/p", InlineStyle::QUOTE | InlineStyle::UNDERLINE),
            (".\n", InlineStyle::QUOTE),
            ("https://y.invalid", InlineStyle::UNDERLINE),
        ]);
        assert!(doc.link_at(quote_end - 2).is_none());
        assert_eq!(doc.link_at(quote_end).unwrap().target, "https://y.invalid");
    }

    #[test]
    fn a_full_quote_budget_keeps_all_original_quotes_text_and_actions() {
        let count = ReaderDocument::MAX_SPANS;
        let mut doc = ReaderDocument::from_plain_owned(">\n".repeat(count) + "https://x.invalid");
        doc.spans = (0..count).map(|i| TextSpan { start: 2*i, end: 2*i+1, style: InlineStyle::QUOTE }).collect();
        let doc = doc.with_plain_links();
        assert_eq!(doc.spans.len(), count);
        assert!(doc.spans.iter().all(|s| s.style == InlineStyle::QUOTE));
        assert_eq!(doc.link_at(2*count).unwrap().target, &doc.text[2*count..]);
    }

    #[test]
    fn no_inferred_authority_partial_bad_tokens_or_unhandled_schemes() {
        let bad = ["www.example.invalid", "user@example.invalid", "xhttps://example.invalid",
            "https://wrong_name.invalid/x", "http://abc.invalid:70000/", "http://u@abc.invalid",
            "https://[not-ip]/x", "mailto://elsewhere", "https://h.invalid/a%QZ", "https://h.invalid/%",
            "https://h.invalid/α", "https://host.invalid/\u{202e}x", "xmpp:person@example.invalid"];
        let s = bad.join(" ") + " https://[2001:db8::1]:443/?q=%C3%A9#t";
        let links = find(&s);
        assert_eq!(links.len(), 1);
        assert_eq!(links[0].target, "https://[2001:db8::1]:443/?q=%C3%A9#t");
    }

    #[test]
    fn budgets_do_not_truncate_the_body_or_turn_an_oversized_prefix_into_a_link() {
        let long = format!("https://h.invalid/{}", "a".repeat(4000));
        let s = format!("https://h.invalid/{} {} https://ok.invalid", "a".repeat(4200), (long.clone()+" ").repeat(17));
        let doc = ReaderDocument::from_plain_body(s.clone());
        assert_eq!(doc.text, s);
        assert_eq!(doc.links.len(), 17);
        assert!(doc.links[..16].iter().all(|link| link.target == long));
        assert_eq!(doc.links.last().unwrap().target, "https://ok.invalid");
        assert_eq!(find(&"https://h.invalid ".repeat(html::MAX_LINKS + 1)).len(), html::MAX_LINKS);
    }
}
