//! The selected envelope belongs to Mail. Native UI borrows its groups only on disclosure.
use smallthingz_native_ui::{mail::desktop_details::{compact_sender, ParticipantText, Participants}, reader_header};
use std::borrow::Cow;
use crate::{draft::{DraftFields, DraftSession}, reader_load::ReadRequest, App};

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct Participant {
    pub name: String,
    pub address: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct SenderOffer<'a> {
    pub address: &'a str,
    pub name: Option<&'a str>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum SenderCopy { Address, NameAndAddress }

impl<'a> SenderOffer<'a> {
    fn new(address: &'a str, name: &'a str) -> Option<Self> {
        // The compact row uses the address itself when it has no personal.
        (!address.is_empty()).then_some(Self { address, name: (!name.is_empty() && name != address).then_some(name) })
    }
}

/// Address.toString() is human-readable clipboard/quote text, not a MIME header.
/// Match Android's quoteAtoms/quoteString; it doesn't escape interior quotes.
fn name_and_address(name: &str, address: String) -> String {
    if name.trim().is_empty() { return address; }
    let atom = name.chars().all(|c| c.is_ascii_alphanumeric() || c.is_whitespace()
        || "!#$%&'*+-/=?^_`{|}~".contains(c));
    let quoted = name.len() >= 2 && name.starts_with('"') && name.ends_with('"');
    if atom || quoted { format!("{name} <{address}>") } else { format!("\"{name}\" <{address}>") }
}

impl Participant {
    pub(crate) fn quote_address(self) -> String { name_and_address(&self.name, self.address) }
}

impl crate::store::RowMeta {
    /// The page already carries the first From tuple. A legacy display-only
    /// author has no separate mailbox, even if its text resembles an address.
    pub(crate) fn reader_sender<'a>(&'a self, from: &'a str) -> (Cow<'a, str>, Cow<'a, str>) {
        let name = self.sender.trim();
        let mailbox = self.address.trim();
        // Packed From uses its exact mailbox when no display name survives;
        // typed authors leave the name empty in that case.
        let name = if !mailbox.is_empty() && (name.is_empty() || name == mailbox) {
            from
        } else { name };
        (compact_sender(name, ""), compact_sender("", mailbox))
    }
}

/// From, Sender, Reply-To, To, Cc, Bcc, in the shared details component's ABI order.
pub(crate) type AddressGroups = [Vec<Participant>; 6];

#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Envelope {
    pub groups: AddressGroups,
    pub incomplete: bool,
    // None when original headers are unavailable. An empty field records a missing or empty Date.
    pub date_header: Option<String>,
}

impl ParticipantText for Participant {
    fn name(&self) -> &str { &self.name }
    fn address(&self) -> &str { &self.address }
}

impl Envelope {
    pub(crate) fn details_date(&self, local: impl FnOnce(i64) -> Option<String>) -> Option<Cow<'_, str>> {
        let header = self.date_header.as_deref()?;
        if header.is_empty() { return Some(Cow::Borrowed("—")); }
        Some(crate::sync::date_header_millis(header.as_bytes()).and_then(local)
            .map_or(Cow::Borrowed(header), Cow::Owned))
    }

    pub(crate) fn presentation(&self) -> Participants<'_, Participant> {
        Participants { groups: self.groups.each_ref().map(Vec::as_slice), incomplete: self.incomplete }
    }
}

impl App {
    /// Frame-time hint from the drawn row only. A display label isn't a mailbox.
    pub(crate) fn sender_offer(&self, key: ReadRequest) -> Option<SenderOffer<'_>> {
        if self.reader_header_key() != Some(key) { return None; }
        let row = &self.messages.iter().find(|row| row.0 == key.id)?.2;
        SenderOffer::new(&row.address, &row.sender)
    }

    pub(crate) fn sender_address(&self, key: ReadRequest) -> Option<&str> {
        Some(self.sender_offer(key)?.address)
    }

    /// Details may disclose the original From even when the compact row lacks
    /// it. Never route a label, Reply-To, or a later From.
    fn verified_sender(&self, key: ReadRequest, offered: &str) -> Option<Participant> {
        if offered.is_empty() { return None; }
        let [from, ..] = self.reader_details(key).ok()?.groups;
        let first = from.into_iter().next()?;
        if first.address != offered { return None; }
        crate::sync::cached_reply(first.address.as_bytes())?;
        if !self.reader_page_current() { return None; }
        // Windows read-only navigation can fall back to the final path if a
        // volume lacks file IDs. Don't activate a sender action on a path alone.
        #[cfg(windows)]
        if !crate::draft::still_at(self.source_file.as_ref()?, &self.profile).ok()? { return None; }
        Some(first)
    }

    pub(crate) fn sender_draft(&self, key: ReadRequest, offered: &str) -> Option<DraftSession> {
        let to = self.verified_sender(key, offered)?.address;
        Some(DraftSession::unsaved(DraftFields { to, ..DraftFields::default() }))
    }

    /// Payload only: platform ownership and delivery stay with the selected menu.
    pub(crate) fn sender_copy(&self, key: ReadRequest, offered: SenderOffer<'_>, action: SenderCopy) -> Option<String> {
        let first = self.verified_sender(key, offered.address)?;
        if SenderOffer::new(&first.address, &first.name)? != offered { return None; }
        match action {
            SenderCopy::Address => Some(first.address),
            SenderCopy::NameAndAddress => Some(name_and_address(offered.name?, first.address)),
        }
    }
}

/// Date and available width use the same pixel coordinate system as the measured font.
pub(crate) fn inline_date(width_px: i32, date_px: i32, font_px: f32, scale: f32) -> bool {
    reader_header::stui_reader_inline_date(width_px, date_px, -1, font_px, scale)
}

#[cfg(test)]
#[path = "reader_sender_draft_tests.rs"]
mod sender_draft_tests;
