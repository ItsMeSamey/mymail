//! Identify mailboxes in the source From field before interpreting any display words.
use super::{decode_words, invalid_display_char, WordField, MAX_FROM};
use mail_backend::mailbox::{parse, Config};

pub(super) const MAX_MAILBOXES: usize = 32;

pub(crate) struct Author {
    pub address: String,
    pub label: Option<String>,
}

fn wsp(s: &str) -> &str {
    s.trim_matches([' ', '\t'])
}

fn label(phrase: &str, words: Option<WordField>) -> Option<String> {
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
        if let Some(words) = words.filter(|_| phrase.contains("=?")) { decode_words(phrase, words) } else { phrase.to_owned() }
    };
    if text.len() > MAX_FROM || text.chars().any(invalid_display_char) {
        return None;
    }
    Some(if text.contains('\t') { text.replace('\t', " ") } else { text })
}

fn author(phrase: &str, address: &str, words: WordField) -> Option<Author> {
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
    let label = if phrase.is_empty() { None } else { Some(label(phrase, Some(words))?).filter(|s| !s.is_empty()) };
    Some(Author { address: address.to_owned(), label })
}

// All or nothing: dropping a malformed author and retaining a later one would silently
// promote that later mailbox into the first-author slot. The unfolded source stays available.
pub(super) fn authors(raw: &str) -> Option<Vec<Author>> {
    mailboxes(raw, WordField::Author, false)
}

pub(super) fn mailboxes(raw: &str, words: WordField, allow_groups: bool) -> Option<Vec<Author>> {
    let mut result = Vec::new();
    let (mut start, mut angle, mut quoted, mut escaped) = (0, None, false, false);
    let mut group_start = None;
    let mut after_group = false;
    let mut groups = 0;
    for (i, b) in raw.bytes().chain(std::iter::once(b',')).enumerate() {
        if after_group {
            match b {
                b' ' | b'\t' => continue,
                b',' => { start = i + 1; after_group = false; continue; }
                _ => return None,
            }
        }
        match b {
            _ if escaped => escaped = false,
            b'\\' if quoted => escaped = true,
            b'"' => quoted = !quoted,
            _ if quoted => (),
            b'<' if angle.is_none() => angle = Some(i),
            b':' if allow_groups && group_start.is_none() && angle.is_none() => {
                if groups == MAX_MAILBOXES || label(wsp(&raw[start..i]), None)?.trim().is_empty() { return None; }
                groups += 1;
                start = i + 1;
                group_start = Some(start);
            }
            b'<' | b'(' | b')' | b':' => return None,
            b',' | b';' => {
                let end_group = b == b';';
                if end_group && group_start.is_none() { return None; }
                let empty_group = end_group && group_start == Some(start) && wsp(&raw[start..i]).is_empty();
                if !empty_group {
                    if result.len() == MAX_MAILBOXES { return None; }
                    let item = match angle.take() {
                        Some(open) => author(&raw[start..open], wsp(&raw[open + 1..i]).strip_suffix('>')?, words)?,
                        None => author("", &raw[start..i], words)?,
                    };
                    result.push(item);
                }
                start = i + 1;
                if end_group { group_start = None; after_group = true; }
            }
            _ => (),
        }
    }
    (!quoted && !escaped && group_start.is_none()).then_some(result)
}

#[cfg(test)]
#[path = "message_sender_tests.rs"]
mod tests;
