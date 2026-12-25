//! Durable pending-command data codec, compatible with the historical Moshi rows.
//!
//! This module performs no queue insertion, transport, authentication or command
//! execution. Unknown mailbox scopes remain held raw JSON rather than being
//! promoted into a current mailbox identity. Java strings retain UTF-16 code
//! units, including isolated surrogates; emitted JSON escapes those units.

mod decode;
mod encode;
mod json;
pub mod actions;
pub mod draft;
pub mod flags;
pub mod local_journal;
pub mod replay;
pub mod review;
pub mod transfer;
mod scope;
mod types;

pub use decode::decode;
pub use encode::encode;
pub use scope::{HeldScope, MailboxScope, Scope};
pub use types::{Command, EncodedCommand, Error, Flag, FolderMutation, JavaString, Record, UidList, UidMap};

/// Whether a durable row names one of the ten historical command schemas.
pub fn supported_name(name: &str) -> bool {
    replay::action(name) != replay::Action::Block
}

/// Empty-folder commands share the legacy queue's replacement policy.
pub fn is_empty_folder(name: &str) -> bool {
    matches!(name, "empty_spam" | "empty_trash")
}

#[cfg(test)]
mod tests;
