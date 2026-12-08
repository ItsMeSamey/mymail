//! Editable mail fields shared by native launchers and composers. Nothing here
//! opens a profile, resolves a contact, or sends a message.
use alloc::string::String;

pub mod mailto;
mod message_id;
pub use message_id::{ReplyId, ReplyTarget};

/// Seed a new reply from the original subject, not its localized Inbox caption.
/// A loaded LocalMessage maps a missing subject to the empty string. Android's
/// composer strips one anchored German marker; it does not trim the user's text.
pub fn reply_subject(mut subject: String) -> String {
    let mut rest = subject.as_str();
    if rest.get(..2).is_some_and(|s| s.eq_ignore_ascii_case("aw")) {
        if let Some(after) = rest[2..].strip_prefix(|c: char| c == ':' || c.is_whitespace()) {
            rest = after.trim_start();
        }
    }
    let skipped = subject.len() - rest.len();
    let prefix = if rest.get(..3).is_some_and(|s| s.eq_ignore_ascii_case("re:")) { "" } else { "Re: " };
    if skipped != 0 || !prefix.is_empty() { subject.replace_range(..skipped, prefix); }
    subject
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Field { To, Cc, Bcc, Subject, Body }

#[derive(Default, Clone, PartialEq, Eq)]
pub struct DraftFields {
    pub to: String,
    pub cc: String,
    pub bcc: String,
    pub subject: String,
    pub body: String,
    pub in_reply_to: Option<ReplyTarget>,
}

impl core::fmt::Debug for DraftFields {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("DraftFields").finish_non_exhaustive()
    }
}

impl DraftFields {
    pub fn is_empty(&self) -> bool {
        self.to.is_empty() && self.cc.is_empty() && self.bcc.is_empty() && self.subject.is_empty() && self.body.is_empty() && self.in_reply_to.is_none()
    }

    pub fn get(&self, field: Field) -> &str {
        match field {
            Field::To => &self.to,
            Field::Cc => &self.cc,
            Field::Bcc => &self.bcc,
            Field::Subject => &self.subject,
            Field::Body => &self.body,
        }
    }

    pub fn get_mut(&mut self, field: Field) -> &mut String {
        match field {
            Field::To => &mut self.to,
            Field::Cc => &mut self.cc,
            Field::Bcc => &mut self.bcc,
            Field::Subject => &mut self.subject,
            Field::Body => &mut self.body,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::reply_subject;

    #[test]
    fn reply_changes_only_the_anchored_marker() {
        for (raw, expected) in [
            ("", "Re: "), ("  ", "Re:   "), ("  RE: hello ", "Re:   RE: hello "),
            ("RE: hello  ", "RE: hello  "), ("Aw:\u{2009}rE: ✓  ", "rE: ✓  "),
            ("aW\u{a0}", "Re: "), ("Aw : hi", "Re: : hi"),
            ("AW: Aw: hi ", "Re: Aw: hi "), ("Awesome", "Re: Awesome"),
            ("AW\u{200b}hi", "Re: AW\u{200b}hi"), ("💌", "Re: 💌"),
        ] {
            assert_eq!(reply_subject(raw.into()), expected);
        }
    }
}
