//! Initial focus for a draft whose recipient editor stores text without Android's chip state.
use mail_backend::mailbox::{self, Config, RecipientValidation};

/// True only when the entire To field can be projected as completed recipients.
/// This hint never supplies an address for delivery or changes the stored spelling.
pub(super) fn complete_recipient_field(field: &str) -> bool {
    // Preserve the single-mailbox rule, including its original whitespace and quoted-local behavior.
    let trimmed = field.trim();
    if complete_mailbox(trimmed.as_bytes(), false) { return true; }
    if field.chars().any(|c| (c.is_control() && c != '\t') || matches!(c, '\u{2028}' | '\u{2029}')) {
        return false;
    }

    let mut rest = field.as_bytes();
    loop {
        let Some(tail) = item(rest) else { return false; };
        match tail.split_first() {
            None => return true,
            Some((b',' | b';', next)) => rest = next,
            _ => return false,
        }
    }
}

fn complete_mailbox(text: &[u8], require_recipient: bool) -> bool {
    let mut units = [0u16; 254];
    if text.is_empty() || text.len() > units.len() || !text.is_ascii() { return false; }
    let units = &mut units[..text.len()];
    for (dst, src) in units.iter_mut().zip(text) { *dst = u16::from(*src); }
    mailbox::parse(units, Config::RELAXED, |_, _, _| ()).is_ok()
        && (!require_recipient || matches!(mailbox::recipient(units), RecipientValidation::Accept))
}

// Skip balanced comments and horizontal whitespace. Comments may contain nested or escaped
// parentheses and separators, but do not become part of the projected mailbox.
fn trivia(mut input: &[u8]) -> Option<&[u8]> {
    loop {
        input = input.trim_ascii_start();
        if input.first() != Some(&b'(') { return Some(input); }
        let mut depth = 1usize;
        input = &input[1..];
        while depth > 0 {
            let (&b, rest) = input.split_first()?;
            input = rest;
            match b {
                b'(' => depth += 1,
                b')' => depth -= 1,
                b'\\' => input = input.get(1..)?,
                _ => (),
            }
        }
    }
}

fn item(mut input: &[u8]) -> Option<&[u8]> {
    let mut words = 0usize;
    let mut word = &[][..];
    let mut display_ok = true;
    loop {
        input = trivia(input)?;
        match input.first() {
            None | Some(b',' | b';') => {
                // A quoted bare local part is handled by the original single-mailbox rule.
                // Android's tolerant tokenizer removes those quotes in an unbracketed list.
                return (words == 1 && !word.starts_with(b"\"") && complete_mailbox(word, true)).then_some(input);
            }
            Some(b'<') if display_ok => {
                let end = input.iter().position(|&b| b == b'>')?;
                if !complete_mailbox(&input[1..end], true) { return None; }
                return trivia(&input[end + 1..]);
            }
            _ => (),
        }

        let mut len = 0;
        let mut quoted = false;
        while let Some(&b) = input.get(len) {
            match b {
                b'"' => quoted = !quoted,
                b'\\' if quoted => { input.get(len + 1)?; len += 1; }
                _ if quoted => (),
                b' ' | b'\t' | b'(' | b',' | b';' | b'<' => break,
                b')' | b'>' | b'\\' | b':' => return None,
                b'@' => display_ok = false,
                _ => (),
            }
            len += 1;
        }
        if len == 0 || quoted { return None; }
        // Only a single uninterrupted word can be a bare addr-spec.
        word = &input[..len];
        words += 1;
        input = &input[len..];
    }
}

#[cfg(test)]
mod tests {
    use super::complete_recipient_field as complete;

    #[test]
    fn complete_labels_comments_and_lists_match_the_android_recipient_examples() {
        for label in ["Alice", "名 前", "😀 très", r#""Last, First""#, r#""D\"oe; Lee""#,
            r#""@lab""#, r"Alex (outer(inner\) tail))"] {
            for comment in ["", " (x)", r" (a\)b(c))"] {
                let first = format!("{label} <one@example.org>{comment}");
                assert!(complete(&first), "{first:?}");
                for sep in [", ", "; ", ","] {
                    assert!(complete(&format!("{first}{sep}two@example.org")), "{first:?}");
                }
            }
        }
        let long = format!("A ({}) <one@example.org>", "x".repeat(90_000));
        assert!(complete(&long));
    }

    #[test]
    fn formatting_never_hides_pending_or_ambiguous_text() {
        for field in ["one@example.org,", "one@example.org, unfinished",
            "one@example.org, Name <other@", "one@example.org,,two@example.org",
            "Alice <one@example.org", "A <one@example.org> tail",
            "one@example.org <two@example.org>", "one@example.org (unclosed",
            "Zoë <nön@example.org>", "A <one@example.org>\r\n",
            "\u{85}A <one@example.org>", "A <one@example.org>\u{2028}",
            r#""pending <one@example.org>"#, r#"A <"a>b"@example.org>"#] {
            assert!(!complete(field), "{field:?}");
        }
    }
}
