//! The selected envelope belongs to Mail. Native UI borrows its groups only on disclosure.
use smallthingz_native_ui::{mail::desktop_details::{compact_sender, ParticipantText, Participants}, reader_header};
use std::borrow::Cow;

#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Participant {
    pub name: String,
    pub address: String,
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

/// Date and available width use the same pixel coordinate system as the measured font.
pub(crate) fn inline_date(width_px: i32, date_px: i32, font_px: f32, scale: f32) -> bool {
    reader_header::stui_reader_inline_date(width_px, date_px, -1, font_px, scale)
}
