//! Decode a compose link into its editable fields before the host chooses how to open it.
use super::DraftFields;
use alloc::{borrow::Cow, string::String, vec::Vec};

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

/// The unfolded threading header is input for the host's normal message-ID
/// parser; it is not a validated ID or permission to reply.
pub struct Mailto {
    pub fields: DraftFields,
    pub in_reply_to_header: Option<String>,
}

pub fn parse(link: &str) -> Result<Mailto, &'static str> {
    let (scheme, rest) = link.split_once(':').ok_or(INVALID)?;
    if !scheme.eq_ignore_ascii_case("mailto") || rest.starts_with("//") || link.contains(char::is_control) {
        return Err(INVALID);
    }
    // Split the encoded URI before decoding. '+' is a literal mailbox character.
    let rest = rest.split('#').next().unwrap_or("");
    let (path, query) = rest.split_once('?').unwrap_or((rest, ""));
    let mut result = DraftFields { to: one_line(path)?.into_owned(), ..DraftFields::default() };
    let (mut subject, mut body) = (false, false);
    let mut in_reply_to_header = None;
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
        } else if name.eq_ignore_ascii_case("in-reply-to") && in_reply_to_header.is_none() && !raw.is_empty() {
            in_reply_to_header = Some(one_line(raw)?.into_owned());
        }
    }
    Ok(Mailto { fields: result, in_reply_to_header })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fields(link: &str) -> Result<DraftFields, &'static str> {
        parse(link).map(|link| link.fields)
    }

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
    fn malformed_input_never_returns_partial_fields() {
        for link in ["not-a-uri", "https://example.invalid", "mailto://example.invalid",
            "mailto:%AB", "mailto:%A", "mailto:a?body=%GG", "mailto:a?body=%00",
            "mailto:a?subject=one%0Atwo", "mailto:a%0D?cc=b", "mailto:a?to=b%00c",
            "mailto:a?cc=b%E2%80%A8c", "mailto:a?in-reply-to=one%0Atwo"] {
            assert!(fields(link).is_err());
        }
    }

    #[test]
    fn keep_the_first_requested_thread_separate_from_editable_fields() {
        let link = parse("mailto:a@example.invalid?In-Reply-To=%3Cthread%40example.invalid%3E&subject=Re%3A%20test&in-reply-to=%3Cother%40example.invalid%3E").unwrap();
        assert_eq!(link.in_reply_to_header.as_deref(), Some("<thread@example.invalid>"));
        assert_eq!(link.fields.subject, "Re: test");
        assert!(parse("mailto:a?in-reply-to=").unwrap().in_reply_to_header.is_none());
    }
}
