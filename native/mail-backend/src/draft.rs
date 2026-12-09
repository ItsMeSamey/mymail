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

/// Unlike Reply, Forward never trims or removes a prefix from the original subject.
pub fn forward_subject(original: Option<&str>) -> String {
    let Some(subject) = original else { return String::new() };
    if subject.get(..4).is_some_and(|s| s.eq_ignore_ascii_case("fwd:")) {
        return String::from(subject);
    }
    let mut result = String::from("Fwd: ");
    result.push_str(subject);
    result
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Field { To, Cc, Bcc, Subject, Body, ReplyTo }

#[derive(Default, Clone, PartialEq, Eq)]
pub struct DraftFields {
    pub to: String,
    pub cc: String,
    pub bcc: String,
    pub subject: String,
    pub body: String,
    /// Raw editable outbound Reply-To. This is separate from the message's ancestry.
    pub reply_to: String,
    /// Explicit option on this outgoing draft, never inferred from a source or mailto.
    /// Like the stock composer it does not make a blank draft nonempty.
    pub request_read_receipt: bool,
    pub in_reply_to: Option<ReplyTarget>,
}

impl core::fmt::Debug for DraftFields {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("DraftFields").finish_non_exhaustive()
    }
}

impl DraftFields {
    pub fn is_empty(&self) -> bool {
        self.to.is_empty() && self.cc.is_empty() && self.bcc.is_empty() && self.subject.is_empty()
            && self.body.is_empty() && self.reply_to.is_empty() && self.in_reply_to.is_none()
    }

    pub fn get(&self, field: Field) -> &str {
        match field {
            Field::To => &self.to,
            Field::Cc => &self.cc,
            Field::Bcc => &self.bcc,
            Field::Subject => &self.subject,
            Field::Body => &self.body,
            Field::ReplyTo => &self.reply_to,
        }
    }

    pub fn get_mut(&mut self, field: Field) -> &mut String {
        match field {
            Field::To => &mut self.to,
            Field::Cc => &mut self.cc,
            Field::Bcc => &mut self.bcc,
            Field::Subject => &mut self.subject,
            Field::Body => &mut self.body,
            Field::ReplyTo => &mut self.reply_to,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{forward_subject, mailto, reply_subject, DraftFields, Field};

    #[test]
    fn outbound_reply_to_is_a_separate_editable_field_not_a_mailto_parameter() {
        assert_eq!([Field::To, Field::Cc, Field::Bcc, Field::Subject, Field::Body, Field::ReplyTo]
            .map(|field| field as usize), [0, 1, 2, 3, 4, 5]);
        let mut fields = DraftFields::default();
        fields.get_mut(Field::ReplyTo).push_str("  未完 <reply@");
        assert!(!fields.is_empty());
        assert_eq!(fields.get(Field::ReplyTo), "  未完 <reply@");
        fields.reply_to.clear();
        assert!(fields.is_empty());

        let draft = mailto::parse("mailto:to@example.invalid?Reply-To=one@invalid&reply%2Dto=two@invalid&in-reply-to=%3Cthread%40id%3E").unwrap();
        assert!(draft.reply_to.is_empty());
        assert_eq!(draft.to, "to@example.invalid");
        assert_eq!(draft.in_reply_to.unwrap().message_id(), "<thread@id>");
    }

    #[test]
    fn external_compose_cannot_enable_an_outgoing_receipt() {
        let fields = mailto::parse("mailto:?Disposition-Notification-To=other%40example.invalid&X-Confirm-Reading-To=x&Return-Receipt-To=y").unwrap();
        assert!(fields.is_empty());
        assert!(!fields.request_read_receipt);
        assert!(DraftFields { request_read_receipt: true, ..DraftFields::default() }.is_empty());
    }

    #[test]
    fn forward_keeps_an_anchored_prefix_and_preserves_the_original_subject() {
        assert_eq!(forward_subject(None), "");
        for (input, expected) in [
            ("", "Fwd: "), ("fWd:  original ", "fWd:  original "), ("FW: x", "Fwd: FW: x"),
            (" Fwd: x", "Fwd:  Fwd: x"), (" Re: x", "Fwd:  Re: x"), ("🔖: x", "Fwd: 🔖: x"),
            ("é文", "Fwd: é文"),
        ] { assert_eq!(forward_subject(Some(input)), expected); }
    }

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
