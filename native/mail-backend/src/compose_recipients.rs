//! Portable recipient editing, restoration, and initial-focus policy.
//! Contact lookup, localized errors and delivery remain host responsibilities.
use crate::mailbox::{self, Config, RecipientValidation};
use alloc::{string::String, vec::Vec};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum RecipientField {
    #[default]
    To,
    Cc,
    Bcc,
}

#[derive(Clone, PartialEq, Eq)]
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
        if (self.last_focused == RecipientField::Cc && !cc_shown)
            || (self.last_focused == RecipientField::Bcc && !bcc_shown) {
            self.last_focused = RecipientField::To;
        }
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
