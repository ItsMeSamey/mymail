//! Decode a compose link into its editable fields before the host chooses how to open it.
use super::{DraftFields, ReplyId};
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

fn has_line_control(text: &str) -> bool {
    text.contains(|c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}'))
}

fn one_line(raw: &str) -> Result<Cow<'_, str>, &'static str> {
    let text = decoded(raw)?;
    if has_line_control(&text) {
        return Err(INVALID);
    }
    Ok(text)
}

fn parts(link: &str) -> Result<(&str, &str), &'static str> {
    let (scheme, rest) = link.split_once(':').ok_or(INVALID)?;
    if !scheme.eq_ignore_ascii_case("mailto") || rest.starts_with("//") || link.contains(char::is_control) {
        return Err(INVALID);
    }
    // Split the encoded URI before decoding. '+' is a literal mailbox character.
    let rest = rest.split('#').next().unwrap_or("");
    Ok(rest.split_once('?').unwrap_or((rest, "")))
}

/// Primary addressee for a native link chooser. Never expose query headers.
pub fn path_recipient(link: &str) -> Option<Cow<'_, str>> {
    let address = one_line(parts(link).ok()?.0).ok()?;
    // Do not strip format controls to manufacture a different addressee. Use
    // Rust's printable Unicode tables. Literal quotes and quoted-pair
    // backslashes are printable even though debug formatting would escape them.
    if address.trim().is_empty() || address.contains('\u{fffd}') ||
        address.split(['"', '\'', '\\']).any(|s| !s.escape_debug().eq(s.chars())) {
        return None;
    }
    Some(address)
}

/// List-Post selects the first lowercase mailto container. An invalid link
/// must not fall through to a different posting destination.
pub fn first_list_post_mailto(header: &str) -> Option<&str> {
    for (start, _) in header.match_indices("<mailto:") {
        let body_start = start + "<mailto:".len();
        let tail = &header[body_start..];
        let end = tail.find(['<', '>', '\r', '\n'])?;
        if end > 0 && tail.as_bytes()[end] == b'>' {
            return Some(&header[start + 1..body_start + end]);
        }
    }
    None
}

pub fn parse(link: &str) -> Result<DraftFields, &'static str> {
    parse_link(link).map(|link| link.fields)
}

/// A launch intent distinguishes an explicitly empty field from an absent one.
pub struct Link {
    pub fields: DraftFields,
    pub has_subject: bool,
    pub has_body: bool,
}

pub fn parse_link(link: &str) -> Result<Link, &'static str> {
    let (path, query) = parts(link)?;
    let mut result = DraftFields { to: one_line(path)?.into_owned(), ..DraftFields::default() };
    let (mut subject, mut body) = (false, false);
    let mut saw_thread = false;
    for pair in query.split('&') {
        let (name, raw) = pair.split_once('=').unwrap_or((pair, ""));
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
        } else if name.eq_ignore_ascii_case("in-reply-to") && !saw_thread {
            saw_thread = true;
            let text = decoded(raw)?;
            result.in_reply_to = ReplyId::from_header(&text).map(Into::into);
            if result.in_reply_to.is_none() && has_line_control(&text) { return Err(INVALID); }
        }
    }
    Ok(Link { fields: result, has_subject: subject, has_body: body })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserve_launch_optionality_and_never_redirect_a_broken_post() {
        let link = parse_link("mailto:?subject=&Subject=later").unwrap();
        assert!(link.has_subject && link.fields.subject.is_empty() && !link.has_body);
        let header = "<https://web.invalid>, <mailto:%FF>, <mailto:second@example.org>";
        assert!(parse(first_list_post_mailto(header).unwrap()).is_err());
        assert_eq!(first_list_post_mailto("<MAILTO:ignored>,\r\n <mailto:?to=a%40b>"), Some("mailto:?to=a%40b"));
    }

    #[test]
    fn chooser_hints_decode_only_the_authored_path_not_recipient_headers() {
        assert!(matches!(path_recipient("MAILTO:one+tag@desk.invalid?bcc=private#fragment"),
            Some(Cow::Borrowed("one+tag@desk.invalid"))));
        assert_eq!(path_recipient("mailto:%C3%89%20%3Cone%40desk.invalid%3E?to=nobody").as_deref(),
            Some("É <one@desk.invalid>"));
        for href in ["mailto:?to=one&bcc=two", "mailto:#private", "mailto://other",
            "https://example.invalid", "mailto:%FF", "mailto:%00", "mailto:%20",
            "mailto:left%E2%80%AEright@desk.invalid", "mailto:a%E2%81%A9b@desk.invalid",
            "mailto:one%E2%80%8Btwo@example.invalid", "mailto:bad%EF%BF%BD@example.invalid"] {
            assert_eq!(path_recipient(href), None);
        }
    }

    #[test]
    fn new_message_preserves_all_editable_fields() {
        let draft = parse("MAILTO:one+tag@example.invalid?to=two@example.invalid&CC=a%2Bb%40example.invalid&cc=c@example.invalid&BcC=hidden@example.invalid&%73ubject=%C3%89%26%3F&body=one%0D%0Atwo%09%2526&subject=second&body=second#ignored").unwrap();
        assert_eq!(draft.to, "one+tag@example.invalid, two@example.invalid");
        assert_eq!(draft.cc, "a+b@example.invalid, c@example.invalid");
        assert_eq!(draft.bcc, "hidden@example.invalid");
        assert_eq!(draft.subject, "É&?");
        assert_eq!(draft.body, "one\ntwo\t%26");
    }

    #[test]
    fn empty_and_repeated_fields_do_not_invent_recipients_or_subjects() {
        assert!(parse("mailto:").unwrap().is_empty());
        let draft = parse("mailto:?cc=&cc=x@example.invalid&subject=&subject=later&attach=file&from=someone&body=a+b").unwrap();
        assert!(draft.to.is_empty() && draft.subject.is_empty());
        assert_eq!(draft.cc, "x@example.invalid");
        assert_eq!(draft.body, "a+b");
        let draft = parse("mailto:team%3Ftag%252B@example.invalid?subject=Review").unwrap();
        assert_eq!(draft.to, "team?tag%2B@example.invalid");
        assert_eq!(draft.subject, "Review");
    }

    #[test]
    fn malformed_input_never_returns_partial_fields() {
        for link in ["not-a-uri", "https://example.invalid", "mailto://example.invalid",
            "mailto:%AB", "mailto:%A", "mailto:a?body=%GG", "mailto:a?body=%00",
            "mailto:a?subject=one%0Atwo", "mailto:a%0D?cc=b", "mailto:a?to=b%00c",
            "mailto:a?cc=b%E2%80%A8c", "mailto:a?in-reply-to=one%0Atwo"] {
            assert!(parse(link).is_err());
        }
    }

    #[test]
    fn keep_the_first_requested_thread_separate_from_editable_fields() {
        let link = parse("mailto:a@example.invalid?In-Reply-To=%3Cthread%40example.invalid%3E&subject=Re%3A%20test&in-reply-to=%3Cother%40example.invalid%3E").unwrap();
        assert_eq!(link.in_reply_to.as_ref().map(|target| target.message_id()), Some("<thread@example.invalid>"));
        assert_eq!(link.subject, "Re: test");
        assert!(link.in_reply_to.unwrap().references().is_none());
        let link = parse("mailto:?in-reply-to=%3Cp%40id%3E&references=%3Cspoof%40id%3E").unwrap();
        assert!(link.in_reply_to.unwrap().references().is_none());
        assert!(parse("mailto:a?in-reply-to=").unwrap().in_reply_to.is_none());
    }
    #[test]
    fn thread_parameter_is_first_wins_even_when_empty_or_invalid() {
        for first in ["in-reply-to", "in-reply-to=", "in-reply-to=junk",
            "in-reply-to=%3Ca%40b%3Ejunk", "in-reply-to=(%3Cignored%40x%3E)"] {
            let uri = alloc::format!("mailto:a@b?{first}&In-Reply-To=%3Cmore%40x%3E&subject=review");
            let link = parse(&uri).unwrap();
            assert!(link.in_reply_to.is_none(), "{first}");
            assert_eq!(link.subject, "review");
        }
        let uri = "mailto:?in-reply-to=(ignore%20%3Cx%40y%3E)%0D%0A%09%3Ca.b.c%40%5B%5D%3E%3Cz%40z%3E";
        assert_eq!(parse(uri).unwrap().in_reply_to.as_ref().map(|target| target.message_id()), Some("<a.b.c@[]>"));
    }
}
