//! Identify mailboxes in the source From field before interpreting any display words.
use super::{decode_words, WordField};
use mail_backend::message_domain::address::parse_source_mailboxes;
pub(crate) use mail_backend::message_domain::address::SourceMailbox as Author;
pub(super) use mail_backend::message_domain::address::SOURCE_MAX_MAILBOXES as MAX_MAILBOXES;

pub(super) fn authors(raw: &str) -> Option<Vec<Author>> {
    mailboxes(raw, WordField::Author, false)
}

pub(super) fn mailboxes(raw: &str, words: WordField, allow_groups: bool) -> Option<Vec<Author>> {
    parse_source_mailboxes(raw, allow_groups, |phrase| decode_words(phrase, words))
}

#[cfg(test)]
#[path = "message_sender_tests.rs"]
mod tests;
