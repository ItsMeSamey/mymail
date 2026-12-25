//! Portable recipient editing, restoration, and initial-focus policy.
//! Contact lookup, localized errors and delivery remain host responsibilities.
use crate::mailbox::{self, Config, RecipientValidation};
use alloc::{string::String, vec::Vec};

pub mod bcc;
pub mod contacts;
pub mod protection;
pub mod tokens;
pub mod reply;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum RecipientField {
    #[default]
    To,
    Cc,
    Bcc,
}

impl RecipientField {
    pub fn after_rows(self, cc: bool, bcc: bool) -> Self {
        match self {
            Self::Cc if !cc => Self::To,
            Self::Bcc if !bcc => Self::To,
            _ => self,
        }
    }
}

pub mod popup;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecipientError { Incomplete(RecipientField), NoRecipients, ContactNoAddress, Parse, NonAscii }

/// A token may be unfinished in an ordinary draft but never non-ASCII.
/// Match Android's last-@ split and ASCII subset of Kotlin isBlank without
/// allocating local-part or hostname strings. This is not the SMTP parser.
pub fn unresolved(units: impl IntoIterator<Item = u16>, complete: bool) -> bool {
    let (mut local, mut part, mut seen) = (false, false, false);
    for unit in units {
        match unit {
            128.. => return true,
            64 => {
                local = seen || part;
                part = false;
                seen = true;
            }
            9..=13 | 28..=32 => (),
            _ => part = true,
        }
    }
    complete && !(local && part)
}

/// Preserve editor error order. Only send examines unfinished text and
/// requires a nonempty envelope; Bcc is never a substitute for a reply target.
pub fn check(
    sending: bool, reply: bool, needs_target: bool, present: [bool; 3], pending: [bool; 3],
    mut incomplete: impl FnMut(RecipientField, bool) -> bool,
) -> Result<(), RecipientError> {
    use RecipientError::{Incomplete, NoRecipients};
    use RecipientField::{To, Cc, Bcc};
    let complete = sending || reply || needs_target;
    for field in [To, Cc, Bcc] {
        if (sending && pending[field as usize]) ||
            (field != Bcc && present[field as usize] && incomplete(field, complete)) {
            return Err(Incomplete(field));
        }
    }
    if !present[0] && !present[1] {
        if needs_target { return Err(Incomplete(To)); }
        if sending && !present[2] { return Err(NoRecipients); }
    }
    Ok(())
}

#[cfg(test)]
#[test]
fn recipient_errors_keep_editor_priority_and_never_count_automatic_bcc_as_a_reply() {
    use RecipientError::Incomplete;
    use RecipientField::{To, Bcc};
    assert_eq!(check(true, false, true, [false, false, true], [false; 3],
        |_, _| false), Err(Incomplete(To)));
    assert_eq!(check(true, false, true, [false; 3], [false, false, true],
        |_, _| false), Err(Incomplete(Bcc)));
    assert_eq!(check(true, false, false, [true; 3], [false, true, false],
        |_, _| true), Err(Incomplete(To)));
    assert!(!unresolved("partial".encode_utf16(), false));
    assert!(unresolved("partial".encode_utf16(), true));
    assert!(unresolved("é@example.org".encode_utf16(), false));
    assert!(unresolved("\u{1f}@example.org".encode_utf16(), true));
    assert!(!unresolved("someone@[192.0.2.1]".encode_utf16(), true));
}

#[derive(Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct RecipientEntry {
    pub address: String,
    pub name: Option<String>,
}

#[derive(Clone, Default, PartialEq, Eq)]
pub struct RecipientEdit {
    tokens: Vec<RecipientEntry>,
    pending: String,
}

impl RecipientEdit {
    /// Preserve existing tokens and incomplete text exactly; a previously
    /// saved address need not pass the parser for newly entered addresses.
    pub fn restore(tokens: Vec<RecipientEntry>, pending: String) -> Self { Self { tokens, pending } }
    pub fn tokens(&self) -> &[RecipientEntry] { &self.tokens }
    pub fn pending(&self) -> &str { &self.pending }
    pub fn set_pending(&mut self, pending: String) { self.pending = pending; }
    pub fn has_content(&self) -> bool { !self.tokens.is_empty() || !self.pending.is_empty() }

    pub fn insert(&mut self, entry: RecipientEntry) -> bool {
        if self.tokens.contains(&entry) { return false; }
        self.tokens.push(entry);
        true
    }

    pub fn remove(&mut self, index: usize) -> Option<RecipientEntry> {
        (index < self.tokens.len()).then(|| self.tokens.remove(index))
    }

    /// Change an alternate in place without moving surrounding tokens.
    pub fn replace(&mut self, index: usize, entry: RecipientEntry) -> bool {
        let Some(previous) = self.tokens.get_mut(index) else { return false; };
        if *previous == entry { return false; }
        *previous = entry;
        true
    }
}

/// To/Cc/Bcc editing snapshot. Row visibility, real UI focus and selection
/// belong to the shared composer view. This preserves the last recipient
/// field separately because it also determines where picked contacts go.
#[derive(Clone, Default, PartialEq, Eq)]
pub struct RecipientEditor {
    fields: [RecipientEdit; 3],
    last_focused: RecipientField,
}

impl RecipientEditor {
    pub fn restore(fields: [RecipientEdit; 3], last_focused: RecipientField) -> Self {
        Self { fields, last_focused }
    }

    pub fn field(&self, field: RecipientField) -> &RecipientEdit { &self.fields[field as usize] }

    pub fn edit(&mut self, field: RecipientField) -> &mut RecipientEdit {
        &mut self.fields[field as usize]
    }

    pub fn last_focused(&self) -> RecipientField { self.last_focused }
    pub fn focus(&mut self, field: RecipientField) { self.last_focused = field; }

    /// Called after the shared composer has applied row visibility.
    pub fn rows_changed(&mut self, cc_shown: bool, bcc_shown: bool) {
        self.last_focused = self.last_focused.after_rows(cc_shown, bcc_shown);
    }
}

/// True only when the entire raw field projects as completed recipients.
/// This hint never supplies an address for delivery or changes the stored spelling.
pub fn complete_recipient_field(field: &str) -> bool {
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
