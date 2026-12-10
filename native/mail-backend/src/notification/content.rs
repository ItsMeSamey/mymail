//! Portable notification formatting policy.
//! The v1 adapter passes presence flags only; it never sends addresses, names or message text.

use alloc::borrow::Cow;
use alloc::string::String;

#[repr(i32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Sender { Missing, From, Recipient }

#[repr(i32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Snippet { None, Text, Encrypted }

#[derive(Debug, PartialEq, Eq)]
struct ContentPlan {
    sender: Sender,
    snippet: Snippet,
    fallback_subject: bool,
    preview_has_subject: bool,
}

fn plan(from_self: bool, from: bool, to: bool, subject: bool, snippet: Snippet) -> ContentPlan {
    let sender = match (from_self, from, to) {
        (true, _, true) => Sender::Recipient,
        (false, true, _) => Sender::From,
        _ => Sender::Missing,
    };
    ContentPlan {
        sender,
        preview_has_subject: include_subject_in_preview(subject, snippet),
        fallback_subject: !subject,
        snippet,
    }
}

/// TEXT with no extracted value is represented as None, not Text("").
pub enum Preview<'a> {
    None,
    Text(&'a str),
    Encrypted,
}

/// Text only. The caller retains the original message reference and address.
pub struct FormattedContent<'a> {
    pub subject: &'a str,
    pub preview: Cow<'a, str>,
    pub summary: Cow<'a, str>,
}

/// Format display text for an in-process native caller. The caller provides localized
/// labels and the selected sender's final display name, including any recipient prefix
/// or no-sender label. Contact lookup, name sanitization and identity remain with its owner.
pub fn format_content<'a>(
    subject: Option<&'a str>,
    preview: Preview<'a>,
    sender_display_name: Option<&str>,
    no_subject: &'a str,
    encrypted: &'a str,
) -> FormattedContent<'a> {
    let (kind, snippet) = match preview {
        Preview::None => (Snippet::None, None),
        Preview::Text(text) => (Snippet::Text, Some(text)),
        Preview::Encrypted => (Snippet::Encrypted, Some(encrypted)),
    };
    let subject = subject.filter(|text| !text.is_empty());
    let show_subject = include_subject_in_preview(subject.is_some(), kind);
    let subject = subject.unwrap_or(no_subject);
    let preview = match (show_subject, snippet) {
        (true, Some(text)) => Cow::Owned(join(subject, '\n', text)),
        (_, None) => Cow::Borrowed(subject),
        (false, Some(text)) => Cow::Borrowed(text),
    };
    let summary = match sender_display_name {
        Some(name) => Cow::Owned(join(name, ' ', subject)),
        None => Cow::Borrowed(subject),
    };
    FormattedContent { subject, preview, summary }
}

fn include_subject_in_preview(has_subject: bool, snippet: Snippet) -> bool {
    has_subject || snippet == Snippet::None
}

fn join(left: &str, separator: char, right: &str) -> String {
    let mut joined = String::with_capacity(left.len() + separator.len_utf8() + right.len());
    joined.push_str(left);
    joined.push(separator);
    joined.push_str(right);
    joined
}

/// Result bits: sender 0–1, snippet 2–3, use fallback subject 4, include subject in
/// preview 5. Returns -1 for an unrecognized preview kind.
#[no_mangle]
pub extern "C" fn mail_notification_content_v1(
    from_self: u8, from: u8, to: u8, subject: u8, preview_kind: i32, text_present: u8,
) -> i32 {
    let snippet = match preview_kind {
        0 => Snippet::None, // No preview or extraction error.
        1 if text_present != 0 => Snippet::Text,
        1 => Snippet::None,
        2 => Snippet::Encrypted,
        _ => return -1,
    };
    let plan = plan(from_self != 0, from != 0, to != 0, subject != 0, snippet);
    plan.sender as i32 | ((plan.snippet as i32) << 2)
        | ((plan.fallback_subject as i32) << 4) | ((plan.preview_has_subject as i32) << 5)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normal_and_self_use_only_their_own_address_role() {
        for from in [false, true] {
            for to in [false, true] {
                let incoming = plan(false, from, to, true, Snippet::Text);
                assert_eq!(incoming.sender, if from { Sender::From } else { Sender::Missing });
                let outgoing = plan(true, from, to, true, Snippet::Text);
                assert_eq!(outgoing.sender, if to { Sender::Recipient } else { Sender::Missing });
            }
        }
    }

    #[test]
    fn preview_wire_cases_preserve_empty_and_encrypted_snippets() {
        // Missing subject: no snippet gets the subject placeholder, present text
        // (including an empty string) or an encryption label stands alone.
        for (kind, present, expected) in [(0,1,48), (1,0,48), (1,1,20), (2,0,24), (2,1,24)] {
            assert_eq!(mail_notification_content_v1(0,0,0,0,kind,present), expected);
        }
        assert_eq!(mail_notification_content_v1(0,1,0,1,1,1), 37);
        assert_eq!(mail_notification_content_v1(1,1,1,1,2,1), 42);
        assert_eq!(mail_notification_content_v1(0,0,0,1,3,1), -1);
    }
}
