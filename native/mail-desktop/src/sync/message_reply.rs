//! Select a direct recipient from the original bounded root headers, never
//! from display text. Keep routing fields distinct from encoded display words.
use super::{message_sender::authors, MAX_FROM, MAX_HEADERS};

fn direct_target<'a>(reply_to: Option<&'a str>, list_post: bool, from: Option<&'a str>) -> Option<&'a str> {
    match reply_to {
        Some(address) => Some(address),
        None if list_post => None, // A list target is not an author.
        None => from,
    }
}

pub(crate) fn direct_reply(header: &[u8], whole_message: bool) -> Option<String> {
    let mut fields: [Option<String>; 2] = [None, None]; // From, Reply-To
    let mut list_post = false;
    let mut slot = None;
    let mut seen = false;
    let mut terminated = false;
    for line in header.get(..header.len().min(MAX_HEADERS))?.split_inclusive(|&b| b == b'\n') {
        let line = line.strip_suffix(b"\n")?;
        let line = line.strip_suffix(b"\r").unwrap_or(line);
        if line.is_empty() {
            terminated = true;
            break;
        }
        if line.iter().any(|&b| (b < 32 && b != b'\t') || b == 127) { return None; }
        let value = if line.starts_with(b" ") || line.starts_with(b"\t") {
            if !seen { return None }
            line
        } else {
            seen = true;
            let colon = line.iter().position(|&b| b == b':')?;
            let name = &line[..colon];
            if name.is_empty() || !name.iter().all(u8::is_ascii_graphic) { return None }
            slot = [b"From".as_slice(), b"Reply-To"].iter().position(|s| name.eq_ignore_ascii_case(s));
            if let Some(i) = slot {
                if fields[i].replace(String::new()).is_some() { return None }
            }
            list_post |= name.eq_ignore_ascii_case(b"List-Post");
            &line[colon+1..]
        };
        if let Some(i) = slot {
            let field = fields[i].as_mut()?;
            if field.len().checked_add(value.len())? > MAX_FROM { return None }
            field.push_str(std::str::from_utf8(value).ok()?);
        }
    }
    // IMAP supplies a prefix of the full RFC822 message; a missing blank line
    // could hide a later Reply-To. Android stores only serialized header lines.
    if !terminated && (whole_message || header.len() > MAX_HEADERS) { return None }
    let single = |raw: &str| {
        let mut people = authors(raw)?;
        (people.len() == 1).then(|| people.pop().unwrap().address)
    };
    let mut from = authors(fields[0].as_deref()?)?;
    let reply = match &fields[1] { Some(v) => Some(single(v)?), None => None };
    // A verified Reply-To is unambiguous even for multiple authors.
    let from = (from.len() == 1).then(|| from.pop().unwrap().address);
    direct_target(reply.as_deref(), list_post, from.as_deref()).map(str::to_owned)
}

/// A stored route is one already-selected addr-spec, not another header or
/// presentation label. Do not widen it to a display name, list, or prefix.
pub(crate) fn cached_reply(value: &[u8]) -> Option<String> {
    if value.len() > MAX_FROM || value.iter().any(|b| b.is_ascii_control()) { return None; }
    let raw = std::str::from_utf8(value).ok()?;
    let mut items = authors(raw)?;
    let only = (items.len() == 1).then(|| items.pop().unwrap())?;
    (only.label.is_none() && only.address == raw).then_some(only.address)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn stored_route_must_remain_an_exact_single_addr_spec() {
        assert_eq!(cached_reply(br#""a  b"@example.invalid"#).as_deref(), Some(r#""a  b"@example.invalid"#));
        for text in ["Other <a@example.invalid>", "a@example.invalid, b@example.invalid",
            " a@example.invalid", "a@example.invalid\r\nBcc: b@example.invalid", ""] {
            assert!(cached_reply(text.as_bytes()).is_none());
        }
    }
    #[test]
    fn multiple_authors_require_an_explicit_unambiguous_reply_to() {
        let authors = "From: a@a.invalid, b@b.invalid\r\nSender: a@a.invalid\r\n";
        assert!(direct_reply(format!("{authors}\r\n").as_bytes(), true).is_none());
        assert_eq!(direct_reply(format!("{authors}Reply-To: team@a.invalid\r\n\r\n").as_bytes(), true).as_deref(), Some("team@a.invalid"));
    }
    #[test]
    fn never_falls_back_from_malformed_or_unresolved_routing() {
        for tail in ["Reply-To: two@a.invalid, two@b.invalid\r\n","Reply-To: bad\r\n",
            "List-Post: <mailto:list@example.invalid>\r\n", "Reply-To: ok@a.invalid\r\nReply-To: bad\r\n",
            "Reply-To : bad\r\n", "broken\r\n"] {
            let header = format!("From: source@a.invalid\r\n{tail}\r\n");
            assert!(direct_reply(header.as_bytes(), true).is_none());
        }
        let raw = b"From: A <author@example.invalid>\r\nReply-To:\r\n Reply <reply@example.invalid>\r\nBcc: blind@example.invalid\r\n\r\nFrom: fake@else.invalid";
        assert_eq!(direct_reply(raw, true).as_deref(), Some("reply@example.invalid"));
        assert_eq!(direct_reply(b"From: a@a.invalid\r\n", false).as_deref(), Some("a@a.invalid"));
        assert!(direct_reply(b"From: a@a.invalid\r\n", true).is_none());
    }
}
