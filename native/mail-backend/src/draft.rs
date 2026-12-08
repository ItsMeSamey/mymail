//! Editable mail fields shared by native launchers and composers. Nothing here
//! opens a profile, resolves a contact, or sends a message.
use alloc::string::String;

pub mod mailto;
mod message_id;
pub use message_id::ReplyId;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Field { To, Cc, Bcc, Subject, Body }

#[derive(Default, Clone, PartialEq, Eq)]
pub struct DraftFields {
    pub to: String,
    pub cc: String,
    pub bcc: String,
    pub subject: String,
    pub body: String,
    pub in_reply_to: Option<ReplyId>,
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
