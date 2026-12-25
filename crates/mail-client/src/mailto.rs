//! Decode a compose link into its editable fields before the host chooses how to open it.
use std::borrow::Cow;

#[derive(Default)]
pub struct DraftFields {
    pub to: String,
    pub cc: String,
    pub bcc: String,
    pub subject: String,
    pub body: String,
    pub in_reply_to: Option<String>,
}

const INVALID: &str = "Invalid mailto link.";

fn decoded(s: &str) -> Result<Cow<'_, str>, &'static str> {
    if !s.as_bytes().contains(&b'%') {
        return Ok(Cow::Borrowed(s));
    }
    let mut out = Vec::with_capacity(s.len());
    let mut bytes = s.bytes();
    while let Some(b) = bytes.next() {
        out.push(if b == b'%' {
            let mut hex = || {
                bytes
                    .next()
                    .and_then(|d| char::from(d).to_digit(16))
                    .ok_or(INVALID)
            };
            (hex()? * 16 + hex()?) as u8
        } else {
            b
        });
    }
    String::from_utf8(out).map(Cow::Owned).map_err(|_| INVALID)
}

fn address(field: &mut String, value: &str) {
    if value.is_empty() {
        return;
    }
    if !field.is_empty() {
        field.push_str(", ");
    }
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
    if !scheme.eq_ignore_ascii_case("mailto")
        || rest.starts_with("//")
        || link.contains(char::is_control)
    {
        return Err(INVALID);
    }
    // Split the encoded URI before decoding. '+' is a literal mailbox character.
    let rest = rest.split('#').next().unwrap_or("");
    Ok(rest.split_once('?').unwrap_or((rest, "")))
}

pub fn parse(link: &str) -> Result<DraftFields, &'static str> {
    let (path, query) = parts(link)?;
    let mut result = DraftFields {
        to: one_line(path)?.into_owned(),
        ..DraftFields::default()
    };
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
            if text.contains(|c: char| c.is_control() && !matches!(c, '\r' | '\n' | '\t')) {
                return Err(INVALID);
            }
            result.body = text.replace("\r\n", "\n").replace('\r', "\n");
            body = true;
        } else if name.eq_ignore_ascii_case("in-reply-to") && !saw_thread {
            saw_thread = true;
            let text = decoded(raw)?;
            result.in_reply_to = text
                .trim()
                .strip_prefix('<')
                .and_then(|s| s.strip_suffix('>'))
                .filter(|s| s.parse::<lettre::Address>().is_ok())
                .map(str::to_owned);
            if result.in_reply_to.is_none() && has_line_control(&text) {
                return Err(INVALID);
            }
        }
    }
    Ok(result)
}
