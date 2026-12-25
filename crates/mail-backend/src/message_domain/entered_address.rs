//! Human-entered address lists, not wire headers, validation or delivery.
//! Preserves AOSP Rfc822Tokenizer semantics (Copyright 2008 The Android
//! Open Source Project, Apache License 2.0), including incomplete input.
use alloc::vec::Vec;
use crate::mailbox::{blank, recipient, RecipientValidation};

/// Bare values require no scratch copy.
pub fn bare(input: &[u16], first: bool) -> bool {
    !input.is_empty() && (first || !blank(input)) && !input.iter().any(|&c| matches!(c, 0 | 32 | 34 | 40 | 44 | 59 | 60))
}

#[derive(Default)]
pub struct Entries {
    text: Vec<u16>,
    spans: Vec<(usize, usize, usize)>,
}

impl Entries {
    pub fn rows(&self) -> impl ExactSizeIterator<Item = (&[u16], Option<&[u16]>)> {
        self.spans.iter().map(|&(start, split, end)| {
            let name = &self.text[start..split];
            if split == end { (name, None) } else { (&self.text[split..end], Some(name)) }
        })
    }

    /// Validate the entered mailboxes in order, compacting only the accepted
    /// prefix. The first unsupported address stops the input without losing
    /// earlier candidates' display names or original UTF-16.
    pub fn for_editor(mut self) -> EditorEntries {
        let mut count = 0;
        let mut unsupported = None;
        for index in 0..self.spans.len() {
            let (start, split, end) = self.spans[index];
            let range = if split == end { (start, split) } else { (split, end) };
            match recipient(&self.text[range.0..range.1]) {
                RecipientValidation::Accept => {
                    self.spans[count] = self.spans[index];
                    count += 1;
                }
                RecipientValidation::Skip => {}
                RecipientValidation::NonAscii => {
                    unsupported = Some(range);
                    break;
                }
            }
        }
        self.spans.truncate(count);
        EditorEntries { entries: self, unsupported }
    }
}

pub struct EditorEntries {
    entries: Entries,
    unsupported: Option<(usize, usize)>,
}

impl EditorEntries {
    pub fn rows(&self) -> impl ExactSizeIterator<Item = (&[u16], Option<&[u16]>)> {
        self.entries.rows()
    }

    pub fn unsupported(&self) -> Option<&[u16]> {
        self.unsupported.map(|(start, end)| &self.entries.text[start..end])
    }
}

#[derive(Clone, Copy)]
enum Mode { Name, Quoted, QuotedEscape, Comment(usize), CommentEscape(usize), Address }

enum Unit { Separator, Name(u16), Address(u16), Ignore }

impl Mode {
    fn read(&mut self, c: u16) -> Unit {
        use Mode::*;
        match *self {
            Name => match c {
                44 | 59 => Unit::Separator,
                34 => { *self = Quoted; Unit::Ignore }
                40 => { *self = Comment(1); Unit::Ignore }
                60 => { *self = Address; Unit::Ignore }
                32 => Unit::Name(0),
                c => Unit::Name(c),
            },
            Quoted => match c {
                34 => { *self = Name; Unit::Ignore }
                92 => { *self = QuotedEscape; Unit::Ignore }
                c => Unit::Name(c),
            },
            QuotedEscape => { *self = Quoted; Unit::Name(c) }
            Comment(depth) => {
                *self = match c {
                    40 => Comment(depth + 1),
                    41 if depth == 1 => Name,
                    41 => Comment(depth - 1),
                    92 => CommentEscape(depth),
                    _ => Comment(depth),
                };
                Unit::Ignore
            }
            CommentEscape(depth) => { *self = Comment(depth); Unit::Ignore }
            Address if c == 62 => { *self = Name; Unit::Ignore }
            Address => Unit::Address(c),
        }
    }
}

/// Only an actual top-level comma or semicolon can commit the current editor
/// candidate. The prefix is the platform's un-tokenized UTF-16 up to the edit.
pub fn completes_on_separator(prefix: &[u16], separator: u16) -> bool {
    if !matches!(separator, 44 | 59) { return false; }
    let mut mode = Mode::Name;
    for &unit in prefix { mode.read(unit); }
    matches!(mode.read(separator), Unit::Separator)
}

/// An unquoted space is pending until a non-space appears on both
/// sides. Unlike repeatedly erasing markers from a builder this is linear.
pub fn parse(input: &[u16], first: bool) -> Result<Entries, ()> {
    let mut rows = Entries::default();
    let mut address = Vec::new();
    let mut mode = Mode::Name;
    let mut start = 0;
    let mut pending = false;
    // Finish incomplete quotes, comments and angles as before, without
    // interpreting structural characters inside them as new recipients.
    for unit in input.iter().map(|&c| mode.read(c)).chain(core::iter::once(Unit::Separator)) {
        match unit {
            Unit::Separator => {
                let split = rows.text.len();
                let mailbox = if address.is_empty() { &rows.text[start..] } else { &address[..] };
                if !mailbox.is_empty() && (first || !blank(mailbox)) {
                    rows.text.try_reserve(address.len()).map_err(|_| ())?;
                    rows.text.append(&mut address);
                    rows.spans.try_reserve(1).map_err(|_| ())?;
                    rows.spans.push((start, split, rows.text.len()));
                    start = rows.text.len();
                    if first { break; }
                } else {
                    rows.text.truncate(start);
                    address.clear();
                }
                pending = false;
            }
            Unit::Address(c) => {
                address.try_reserve(1).map_err(|_| ())?;
                address.push(c);
            }
            Unit::Name(0) => pending = rows.text.len() > start && rows.text.last() != Some(&32),
            Unit::Name(c) => {
                rows.text.try_reserve(2).map_err(|_| ())?;
                if pending && c != 32 { rows.text.push(32); }
                pending = false;
                rows.text.push(c);
            }
            Unit::Ignore => (),
        }
    }
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::string::String;

    #[test]
    fn typed_delimiter_uses_the_same_quote_comment_and_angle_rules_as_parsing() {
        for prefix in [
            "\"Doe", "\"escaped \\", "a (outer(inner)", "a (comment\\)",
            "Display <mail", "Display <\"still angle",
        ] {
            let units: Vec<_> = prefix.encode_utf16().collect();
            assert!(!completes_on_separator(&units, ',' as u16), "{prefix}");
            assert!(!completes_on_separator(&units, ';' as u16), "{prefix}");
        }
        for prefix in ["", "\"Doe, Jane\" <j@example.invalid>", "a (outer(inner))", "b (escaped\\))", "a <b>"] {
            let units: Vec<_> = prefix.encode_utf16().collect();
            assert!(completes_on_separator(&units, ',' as u16), "{prefix}");
            assert!(completes_on_separator(&units, ';' as u16), "{prefix}");
            assert!(!completes_on_separator(&units, ':' as u16), "{prefix}");
        }
    }

    #[test]
    fn shared_lexer_keeps_incomplete_atoms_and_the_first_or_all_receipt() {
        let units: Vec<_> = "\"Doe, Jane\" (ignore; this) <j@example.invalid>; candidate <raw,semi;".encode_utf16().collect();
        let parsed = parse(&units, false).unwrap();
        let rows: Vec<_> = parsed.rows().map(|(mail, personal)| (
            String::from_utf16_lossy(mail), personal.map(String::from_utf16_lossy),
        )).collect();
        assert_eq!(rows, [
            (String::from("j@example.invalid"), Some(String::from("Doe, Jane"))),
            (String::from("raw,semi;"), Some(String::from("candidate"))),
        ]);
        let first = parse(&units, true).unwrap();
        assert_eq!(first.rows().len(), 1);

        let malformed = [b'"' as u16, 0xd800, b',' as u16, b'\\' as u16];
        let parsed = parse(&malformed, false).unwrap();
        assert_eq!(parsed.rows().next(), Some((&[0xd800, b',' as u16][..], None)));
        assert!(!completes_on_separator(&malformed, b',' as u16));
    }

    #[test]
    fn editor_admission_filters_only_the_prefix_before_the_first_unsupported_mailbox() {
        let units: Vec<_> = "bad; Démo <a@example.invalid>; bad@x/y; b@example.invalid; 名@x; c@example.invalid"
            .encode_utf16().collect();
        let editor = parse(&units, false).unwrap().for_editor();
        let rows: Vec<_> = editor.rows().map(|(address, label)| (
            String::from_utf16_lossy(address), label.map(String::from_utf16_lossy),
        )).collect();
        assert_eq!(rows, [
            (String::from("a@example.invalid"), Some(String::from("Démo"))),
            (String::from("b@example.invalid"), None),
        ]);
        assert_eq!(editor.unsupported().map(String::from_utf16_lossy).as_deref(), Some("名@x"));
    }
}
