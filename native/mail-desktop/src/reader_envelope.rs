//! The selected envelope belongs to Mail. Native UI borrows its groups only on disclosure.
use smallthingz_native_ui::{mail::desktop_details::{ParticipantText, Participants}, reader_header};

#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Participant {
    pub name: String,
    pub address: String,
}

/// From, Sender, Reply-To, To, Cc, Bcc, in the shared details component's ABI order.
pub(crate) type AddressGroups = [Vec<Participant>; 6];

#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Envelope {
    pub groups: AddressGroups,
    pub incomplete: bool,
}

impl ParticipantText for Participant {
    fn name(&self) -> &str { &self.name }
    fn address(&self) -> &str { &self.address }
}

impl Envelope {
    pub(crate) fn presentation(&self) -> Participants<'_, Participant> {
        Participants { groups: self.groups.each_ref().map(Vec::as_slice), incomplete: self.incomplete }
    }
}

/// Date and available width use the same pixel coordinate system as the measured font.
pub(crate) fn inline_date(width_px: i32, date_px: i32, font_px: f32, scale: f32) -> bool {
    reader_header::stui_reader_inline_date(width_px, date_px, -1, font_px, scale)
}
