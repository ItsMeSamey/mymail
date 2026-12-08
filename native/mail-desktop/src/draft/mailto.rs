//! An external mailto link seeds an unsent draft. Only editable fields enter
//! the composer; the link does not select a profile or initiate delivery.
use super::DraftFields;
use std::borrow::Cow;

const INVALID: &str = "Invalid mailto link.";

fn decoded(s: &str) -> Result<Cow<'_, str>, &'static str> {
    if !s.as_bytes().contains(&b'%') { return Ok(Cow::Borrowed(s)); }
    let mut out = Vec::with_capacity(s.len());
    let mut bytes = s.bytes();
    while let Some(b) = bytes.next() {
        out.push(if b == b'%' {
            let mut hex = || bytes.next().and_then(|d| char::from(d).to_digit(16)).ok_or(INVALID);
            (hex()? * 16 + hex()?) as u8
        } else { b });
    }
    String::from_utf8(out).map(Cow::Owned).map_err(|_| INVALID)
}

fn address(field: &mut String, value: &str) {
    if value.is_empty() { return; }
    if !field.is_empty() { field.push_str(", "); }
    field.push_str(value);
}

fn one_line(raw: &str) -> Result<Cow<'_, str>, &'static str> {
    let text = decoded(raw)?;
    if text.contains(|c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}')) {
        return Err(INVALID);
    }
    Ok(text)
}

pub(crate) fn fields(link: &str) -> Result<DraftFields, &'static str> {
    let (scheme, rest) = link.split_once(':').ok_or(INVALID)?;
    if !scheme.eq_ignore_ascii_case("mailto") || rest.starts_with("//") || link.contains(char::is_control) {
        return Err(INVALID);
    }
    // Split the encoded URI before decoding. '+' is a literal mailbox character.
    let rest = rest.split('#').next().unwrap_or("");
    let (path, query) = rest.split_once('?').unwrap_or((rest, ""));
    let mut result = DraftFields { to: one_line(path)?.into_owned(), ..DraftFields::default() };
    let (mut subject, mut body) = (false, false);
    for pair in query.split('&') {
        let Some((name, raw)) = pair.split_once('=') else { continue };
        let name = decoded(name)?;
        if name.eq_ignore_ascii_case("to") {
            address(&mut result.to, &one_line(raw)?);
        } else if name.eq_ignore_ascii_case("cc") {
            address(&mut result.cc, &one_line(raw)?);
        } else if name.eq_ignore_ascii_case("bcc") {
            address(&mut result.bcc, &one_line(raw)?);
        } else if name.eq_ignore_ascii_case("subject") && !subject {
            result.subject = one_line(raw)?.into_owned();
            subject = true;
        } else if name.eq_ignore_ascii_case("body") && !body {
            let text = decoded(raw)?;
            if text.contains(|c: char| c.is_control() && !matches!(c, '\r'|'\n'|'\t')) {
                return Err(INVALID);
            }
            result.body = text.replace("\r\n", "\n").replace('\r', "\n");
            body = true;
        } else if name.eq_ignore_ascii_case("in-reply-to") && !raw.is_empty() {
            // Desktop drafts have no message-id field. Do not silently create
            // a new conversation when the user intended a threaded response.
            return Err("This desktop composer cannot open threaded mailto replies yet.");
        }
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_message_preserves_all_editable_fields() {
        let draft = fields("MAILTO:one+tag@example.invalid?to=two@example.invalid&CC=a%2Bb%40example.invalid&cc=c@example.invalid&BcC=hidden@example.invalid&%73ubject=%C3%89%26%3F&body=one%0D%0Atwo%09%2526&subject=second&body=second#ignored").unwrap();
        assert_eq!(draft.to, "one+tag@example.invalid, two@example.invalid");
        assert_eq!(draft.cc, "a+b@example.invalid, c@example.invalid");
        assert_eq!(draft.bcc, "hidden@example.invalid");
        assert_eq!(draft.subject, "É&?");
        assert_eq!(draft.body, "one\ntwo\t%26");
    }

    #[test]
    fn empty_and_repeated_fields_do_not_invent_recipients_or_subjects() {
        assert!(fields("mailto:").unwrap().is_empty());
        let draft = fields("mailto:?cc=&cc=x@example.invalid&subject=&subject=later&attach=file&from=someone&body=a+b").unwrap();
        assert!(draft.to.is_empty() && draft.subject.is_empty());
        assert_eq!(draft.cc, "x@example.invalid");
        assert_eq!(draft.body, "a+b");
        let draft = fields("mailto:team%3Ftag%252B@example.invalid?subject=Review").unwrap();
        assert_eq!(draft.to, "team?tag%2B@example.invalid");
        assert_eq!(draft.subject, "Review");
    }

    #[test]
    fn malformed_input_never_opens_a_partial_or_unthreaded_draft() {
        for link in ["not-a-uri", "https://example.invalid", "mailto://example.invalid",
            "mailto:%AB", "mailto:%A", "mailto:a?body=%GG", "mailto:a?body=%00",
            "mailto:a?subject=one%0Atwo", "mailto:a%0D?cc=b", "mailto:a?to=b%00c",
            "mailto:a?cc=b%E2%80%A8c", "mailto:a?in-reply-to=%3Cabc%40example.invalid%3E"] {
            assert!(fields(link).is_err());
        }
    }
}
