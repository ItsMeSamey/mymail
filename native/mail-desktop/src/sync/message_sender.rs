//! Identify mailboxes in the source From field before interpreting any display words.
use super::{decode_words, invalid_display_char, WordField, MAX_FROM};
use mail_backend::mailbox::{parse, Config};

pub(crate) struct Author {
    pub address: String,
    pub label: Option<String>,
}

fn wsp(s: &str) -> &str {
    s.trim_matches([' ', '\t'])
}

fn label(phrase: &str) -> Option<String> {
    let text = if let Some(inner) = phrase.strip_prefix('"') {
        // Encoded words have no special meaning inside a quoted-string.
        let mut chars = inner.strip_suffix('"')?.chars();
        let mut text = String::with_capacity(inner.len());
        while let Some(c) = chars.next() {
            text.push(match c {
                '"' => return None,
                '\\' => chars.next()?,
                c => c,
            });
        }
        text
    } else {
        // Comments, groups, mixed quoted phrases and obsolete routes stay opaque.
        if phrase.contains(['"', '\\', '@', '[', ']', '(', ')', ':', ';', '<', '>']) {
            return None;
        }
        if phrase.contains("=?") { decode_words(phrase, WordField::Author) } else { phrase.to_owned() }
    };
    if text.len() > MAX_FROM || text.chars().any(invalid_display_char) {
        return None;
    }
    Some(if text.contains('\t') { text.replace('\t', " ") } else { text })
}

fn author(phrase: &str, address: &str) -> Option<Author> {
    let address = wsp(address);
    // This address grammar is ASCII. Keep ordinary addr-spec validation on the stack.
    if !address.is_ascii() { return None; }
    let mut short = [0u16; 128];
    let long;
    let wire = if address.len() <= short.len() {
        for (dst, byte) in short.iter_mut().zip(address.bytes()) { *dst = u16::from(byte); }
        &short[..address.len()]
    } else {
        long = address.bytes().map(u16::from).collect::<Vec<_>>();
        &long[..]
    };
    parse(wire, Config::RELAXED, |_, _, _| ()).ok()?;
    let phrase = wsp(phrase);
    let label = if phrase.is_empty() { None } else { Some(label(phrase)?).filter(|s| !s.is_empty()) };
    Some(Author { address: address.to_owned(), label })
}

// All or nothing: dropping a malformed author and retaining a later one would silently
// promote that later mailbox into the first-author slot. The unfolded source stays available.
pub(super) fn authors(raw: &str) -> Option<Vec<Author>> {
    const MAX_AUTHORS: usize = 32;
    let mut result = Vec::new();
    let (mut start, mut angle, mut quoted, mut escaped) = (0, None, false, false);
    for (i, b) in raw.bytes().chain(std::iter::once(b',')).enumerate() {
        match b {
            _ if escaped => escaped = false,
            b'\\' if quoted => escaped = true,
            b'"' => quoted = !quoted,
            _ if quoted => (),
            b'<' if angle.is_none() => angle = Some(i),
            b'<' | b'(' | b')' | b':' | b';' => return None,
            b',' => {
                if result.len() == MAX_AUTHORS { return None; }
                let item = match angle.take() {
                    Some(open) => author(&raw[start..open], wsp(&raw[open + 1..i]).strip_suffix('>')?)?,
                    None => author("", &raw[start..i])?,
                };
                result.push(item);
                start = i + 1;
            }
            _ => (),
        }
    }
    (!quoted && !escaped).then_some(result)
}

#[cfg(test)]
#[path = "message_sender_tests.rs"]
mod tests;
