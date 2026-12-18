//! Incoming header addresses, not SMTP validation or compose tokenization.
//! Grammar and mailbox projection follow Apache James mime4j's AddressListParser
//! and Builder (Apache License 2.0).
use alloc::{borrow::Cow, string::String, vec::Vec};

#[derive(Clone, mail_pii::PiiSafe, Eq, PartialEq)]
#[pii(has_pii)]
pub struct HeaderMailbox {
    #[pii(mask)]
    pub address: String,
    pub personal: Option<String>,
}

#[cfg(test)]
mod pii_tests {
    use super::*;

    #[test]
    fn mailbox_masks_address_but_keeps_the_display_label() {
        let mailbox = HeaderMailbox {
            address: "fixture@example.invalid".into(),
            personal: Some("Fixture label".into()),
        };
        let formatted = alloc::format!("{mailbox:?}");
        assert!(formatted.contains("address = <sensitive>"));
        assert!(formatted.contains("personal = Fixture label"));
        assert!(!formatted.contains(mailbox.address.as_str()));
        assert_eq!(formatted, alloc::format!("{mailbox}"));
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AddressError { InvalidSyntax }
use AddressError::InvalidSyntax;
type Result<T> = core::result::Result<T, AddressError>;

#[derive(Clone, Copy, Eq, PartialEq)]
enum Kind { Atom, Quoted, Literal, Punct(u8) }
struct Token<'a> {
    kind: Kind,
    text: Cow<'a, str>,
    gap: &'a str,
}
fn horizontal(c: u8) -> bool { matches!(c, b' ' | b'\t') }
fn atom(c: u8) -> bool {
    c.is_ascii_alphanumeric() || b"!#$%&'*+-/=?^_\x60{|}~".contains(&c) || c >= 128
}
fn escaped_end(value: &str, i: usize) -> Result<usize> {
    let ch = value.get(i..).and_then(|tail| tail.chars().next()).ok_or(InvalidSyntax)?;
    if ch.is_ascii_control() && ch != '\t' { return Err(InvalidSyntax); }
    Ok(i + ch.len_utf8())
}
fn delimited(value: &str, end: u8) -> Result<(Cow<'_, str>, &str)> {
    let mut output = None::<String>;
    let (mut start, mut i) = (0, 0);
    while let Some(&c) = value.as_bytes().get(i) {
        if c == end {
            let text = match output {
                Some(mut output) => {
                    output.push_str(&value[start..i]);
                    Cow::Owned(output)
                }
                None => Cow::Borrowed(&value[..i]),
            };
            return Ok((text, &value[i + 1..]));
        }
        if c == b'\\' {
            let output = output.get_or_insert_with(String::new);
            output.push_str(&value[start..i]);
            let escaped = i + 1;
            i = escaped_end(value, escaped)?;
            output.push_str(&value[escaped..i]);
            start = i;
        } else if (c.is_ascii_control() && !horizontal(c)) || (end == b']' && c == b'[') {
            return Err(InvalidSyntax);
        } else {
            i += 1;
        }
    }
    Err(InvalidSyntax)
}
fn trivia<'a>(mut input: &'a str, mut whitespace: Option<&mut String>) -> Result<&'a str> {
    loop {
        let trimmed = input.trim_start_matches([' ', '\t']);
        if let Some(out) = whitespace.as_deref_mut() {
            out.push_str(&input[..input.len() - trimmed.len()]);
        }
        input = trimmed;
        if !input.starts_with('(') { return Ok(input); }
        let (mut level, mut i) = (1usize, 1);
        while level != 0 {
            match *input.as_bytes().get(i).ok_or(InvalidSyntax)? {
                b'(' => level += 1,
                b')' => level -= 1,
                b'\\' => { i = escaped_end(input, i + 1)?; continue; }
                c if c.is_ascii_control() && !horizontal(c) => return Err(InvalidSyntax),
                _ => (),
            }
            i += 1;
        }
        input = &input[i..];
    }
}
fn tokenize(mut input: &str) -> Result<Vec<Token<'_>>> {
    let mut tokens = Vec::new();
    loop {
        let rest = trivia(input, None)?;
        let gap = &input[..input.len() - rest.len()];
        let Some(&first) = rest.as_bytes().first() else { return Ok(tokens); };
        let (kind, text, tail) = match first {
            b'"' | b'[' => {
                let (kind, end) = if first == b'"' { (Kind::Quoted, b'"') } else { (Kind::Literal, b']') };
                let (text, tail) = delimited(&rest[1..], end)?;
                (kind, text, tail)
            }
            b'@' | b'.' | b',' | b':' | b';' | b'<' | b'>' => {
                (Kind::Punct(first), Cow::Borrowed(&rest[..1]), &rest[1..])
            }
            c if atom(c) => {
                // DOTATOM begins with ATEXT; later characters can include
                // periods, even consecutive or terminal periods.
                let end = rest.bytes().take_while(|&c| atom(c) || c == b'.').count();
                (Kind::Atom, Cow::Borrowed(&rest[..end]), &rest[end..])
            }
            _ => return Err(InvalidSyntax),
        };
        tokens.push(Token { kind, text, gap });
        input = tail;
    }
}
fn word(kind: Kind) -> bool { matches!(kind, Kind::Atom | Kind::Quoted) }

struct Parser<'tokens, 'input> { tokens: &'tokens [Token<'input>], pos: usize }
impl Parser<'_, '_> {
    fn kind(&self) -> Option<Kind> { self.tokens.get(self.pos).map(|token| token.kind) }

    fn take(&mut self, punct: u8) -> bool {
        if self.kind() != Some(Kind::Punct(punct)) { return false; }
        self.pos += 1;
        true
    }

    fn expect(&mut self, punct: u8) -> Result<()> {
        self.take(punct).then_some(()).ok_or(InvalidSyntax)
    }

    fn dotted(&mut self, address: &mut String, quoted: bool) -> Result<()> {
        loop {
            let token = self.tokens.get(self.pos).ok_or(InvalidSyntax)?;
            if token.kind != Kind::Atom && !(quoted && token.kind == Kind::Quoted) {
                return Err(InvalidSyntax);
            }
            address.push_str(&token.text);
            self.pos += 1;
            if self.take(b'.') {
                address.push('.');
            } else if self.kind().is_some_and(|kind| kind == Kind::Atom || (quoted && kind == Kind::Quoted)) {
                if !token.text.ends_with('.') { return Err(InvalidSyntax); }
            } else {
                return Ok(());
            }
        }
    }

    fn domain(&mut self, address: &mut String) -> Result<()> {
        if self.kind() == Some(Kind::Literal) {
            address.push('[');
            address.push_str(&self.tokens[self.pos].text);
            address.push(']');
            self.pos += 1;
            Ok(())
        } else {
            self.dotted(address, false)
        }
    }

    fn addr_spec(&mut self) -> Result<String> {
        let mut address = String::new();
        self.dotted(&mut address, true)?;
        self.expect(b'@')?;
        address.push('@');
        self.domain(&mut address)?;
        Ok(address)
    }

    fn angle(&mut self) -> Result<String> {
        // Obsolete source routes do not appear in the projected Address.
        if self.kind() == Some(Kind::Punct(b'@')) {
            let mut discarded = String::new();
            loop {
                self.expect(b'@')?;
                self.domain(&mut discarded)?;
                discarded.clear();
                if self.take(b':') { break; }
                while self.take(b',') {}
            }
        }
        let address = self.addr_spec()?;
        self.expect(b'>')?;
        Ok(address)
    }

    // Periods in display names are part of DOTATOM tokens.
    fn phrase_end(&self) -> usize {
        let mut end = self.pos;
        if self.kind().is_some_and(word) {
            while self.tokens.get(end).is_some_and(|t| word(t.kind)) {
                end += 1;
            }
        }
        end
    }

    fn phrase(&mut self, end: usize) -> Result<String> {
        let mut raw = String::new();
        for (i, token) in self.tokens[self.pos..end].iter().enumerate() {
            // Builder includes the original WS special tokens, dropping comments
            // and trivia before the first word and after the last word.
            if i != 0 { trivia(token.gap, Some(&mut raw))?; }
            raw.push_str(&token.text);
        }
        self.pos = end;
        Ok(raw)
    }

    fn mailbox(&mut self, end: usize, decode: &mut impl FnMut(&str) -> String) -> Result<HeaderMailbox> {
        let (address, personal) = if self.tokens.get(end).is_some_and(|t| t.kind == Kind::Punct(b'<')) {
            let phrase = (end > self.pos).then(|| self.phrase(end)).transpose()?;
            self.pos += 1;
            let address = self.angle()?;
            (address, phrase.map(|phrase| decode(&phrase)))
        } else {
            (self.addr_spec()?, None)
        };
        Ok(HeaderMailbox { address, personal })
    }

    fn list(&mut self, group: bool, output: &mut Vec<HeaderMailbox>,
            decode: &mut impl FnMut(&str) -> String) -> Result<()> {
        loop {
            if group && self.take(b';') { return Ok(()); }
            if self.kind().is_none() { return if group { Err(InvalidSyntax) } else { Ok(()) }; }
            if self.take(b',') { continue; } // Empty slots in obsolete lists.
            let end = self.phrase_end();
            if !group && end > self.pos && self.tokens.get(end).is_some_and(|t| t.kind == Kind::Punct(b':')) {
                self.pos = end + 1; // Group labels are not exposed by flatten().
                self.list(true, output, decode)?;
            } else {
                output.push(self.mailbox(end, decode)?);
            }
            if !self.take(b',') {
                return if group { self.expect(b';') }
                    else if self.kind().is_none() { Ok(()) }
                    else { Err(InvalidSyntax) };
            }
        }
    }
}

/// Parse an already unfolded field without yielding a partial list on failure.
/// RFC 2047 decoding is applied only inside a parsed display phrase; the
/// decoder owns charset support and the preservation of undecodable words.
/// Retain non-UTF-8 values in the raw header block instead of guessing.
pub fn parse_list(value: &str, mut decode_phrase: impl FnMut(&str) -> String) -> Result<Vec<HeaderMailbox>> {
    let tokens = tokenize(value)?;
    let mut output = Vec::new();
    Parser { tokens: &tokens, pos: 0 }.list(false, &mut output, &mut decode_phrase)?;
    Ok(output)
}

use alloc::borrow::ToOwned;
use crate::{mailbox::{parse, Config}, mime_structure::{invalid_header_char as invalid_display_char, MAX_FROM}};

pub const SOURCE_MAX_MAILBOXES: usize = 32;

pub struct SourceMailbox {
    pub address: String,
    pub label: Option<String>,
}

fn wsp(s: &str) -> &str {
    s.trim_matches([' ', '\t'])
}

fn label(phrase: &str, decode: Option<&mut dyn FnMut(&str) -> String>) -> Option<String> {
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
        if let Some(decode) = decode.filter(|_| phrase.contains("=?")) { decode(phrase) } else { phrase.to_owned() }
    };
    if text.len() > MAX_FROM || text.chars().any(invalid_display_char) {
        return None;
    }
    Some(if text.contains('\t') { text.replace('\t', " ") } else { text })
}

fn author(phrase: &str, address: &str, decode: &mut dyn FnMut(&str) -> String) -> Option<SourceMailbox> {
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
    let label = if phrase.is_empty() { None } else { Some(label(phrase, Some(decode))?).filter(|s| !s.is_empty()) };
    Some(SourceMailbox { address: address.to_owned(), label })
}

/// Parse the restricted source-mailbox syntax of desktop intake and routing.
/// Unlike [parse_list], preserve the validated address exactly and reject the
/// entire list on error, including empty slots, comments and obsolete routes.
pub fn parse_source_mailboxes(raw: &str, allow_groups: bool, mut decode: impl FnMut(&str) -> String) -> Option<Vec<SourceMailbox>> {
    let mut result = Vec::new();
    let (mut start, mut angle, mut quoted, mut escaped) = (0, None, false, false);
    let mut group_start = None;
    let mut after_group = false;
    let mut groups = 0;
    for (i, b) in raw.bytes().chain(core::iter::once(b',')).enumerate() {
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
                if groups == SOURCE_MAX_MAILBOXES || label(wsp(&raw[start..i]), None)?.trim().is_empty() { return None; }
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
                    if result.len() == SOURCE_MAX_MAILBOXES { return None; }
                    let item = match angle.take() {
                        Some(open) => author(&raw[start..open], wsp(&raw[open + 1..i]).strip_suffix('>')?, &mut decode)?,
                        None => author("", &raw[start..i], &mut decode)?,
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
