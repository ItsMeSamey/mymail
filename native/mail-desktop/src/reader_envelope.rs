//! The selected envelope belongs to Mail. Native UI borrows its groups only on disclosure.
#[cfg(feature = "legacy-ui")]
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

// Kotlin isBlank uses Character.isWhitespace or isSpaceChar. Unlike Unicode
// White_Space (used by Android ICU's regex \s), that includes IS4..IS1, not NEL.
fn kotlin_space(c: char) -> bool {
    matches!(c, '\u{1c}'..='\u{1f}') || (c != '\u{85}' && c.is_whitespace())
}

/// Address.toString() is human-readable clipboard/quote text, not a MIME header.
fn name_and_address(name: &str, address: String) -> String {
    if name.chars().all(kotlin_space) { return address; }
    let mut text = String::new();
    append_personal(&mut text, name, &address);
    text
}

fn append_personal(out: &mut String, name: &str, address: &str) {
    let atom = name.chars().all(|c| c.is_ascii_alphanumeric() || c.is_whitespace()
        || "!#$%&'*+-/=?^_`{|}~".contains(c));
    // Address.quoteString recognizes ^".*"$ with ICU's default (non-DOTALL)
    // dot. Don't strip, fold or escape the original display text.
    let quoted = name.len() >= 2 && name.starts_with('"') && name.ends_with('"')
        && !name.contains(['\n', '\x0b', '\x0c', '\r', '\u{85}', '\u{2028}', '\u{2029}']);
    if !atom && !quoted { out.push('"'); }
    out.push_str(name);
    if !atom && !quoted { out.push('"'); }
    out.push_str(" <");
    out.push_str(address);
    out.push('>');
}

impl Participant {
    pub(crate) fn append_quote_address(&self, out: &mut String) {
        if self.name.chars().all(kotlin_space) { out.push_str(&self.address); }
        else { append_personal(out, &self.name, &self.address); }
    }
    pub(crate) fn quote_address(self) -> String { name_and_address(&self.name, self.address) }
}

#[cfg(feature = "legacy-ui")]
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

pub(crate) const COMPACT_NAMES: usize = 5;

/// Borrow the bounded display candidates without allocating on every resize.
/// The additional count always reflects the full accepted envelope.
#[derive(Default)]
pub(crate) struct RecipientNames<'a> {
    slots: [&'a str; COMPACT_NAMES],
    len: usize,
    pub total: i32,
}

impl<'a> RecipientNames<'a> {
    pub fn collect(people: Option<&'a CompactRecipients>, show_names: bool, me: &'a str) -> Self {
        let mut out = Self::default();
        if let Some(people) = people {
            out.total = i32::try_from(people.total()).unwrap_or(i32::MAX);
            for (slot, name) in out.slots.iter_mut().zip(people.names(show_names, me)) {
                *slot = name;
                out.len += 1;
            }
        }
        out
    }

    pub fn names(&self) -> &[&'a str] { &self.slots[..self.len] }
}

/// The SDK synchronously borrows the measuring callback. Keep the FFI, count
/// validation and packed result in one place, away from both widget adapters.
#[cfg(feature = "legacy-ui")]
pub(crate) fn select_recipients<F: FnMut(bool, i32) -> i32>(
    names: usize, total: i32, width: i32, gap: i32, mut measure: F,
) -> Option<(usize, i32)> {
    use std::ffi::c_void;
    extern "C" fn invoke<F: FnMut(bool, i32) -> i32>(p: *mut c_void, badge: bool, n: i32) -> i32 {
        let measure = unsafe { &mut *p.cast::<F>() };
        measure(badge, n)
    }
    if !(1..=COMPACT_NAMES).contains(&names) || total < names as i32 || width <= 0 { return None; }
    let selected = smallthingz_native_ui::reader_header::stui_reader_recipient_selection(
        names as i32, COMPACT_NAMES as i32, total, width, gap, std::ptr::from_mut(&mut measure).cast(), invoke::<F>,
    );
    let (shown, extra) = ((selected >> 32) as usize, selected as i32);
    ((1..=names).contains(&shown) && extra == total - shown as i32).then_some((shown, extra))
}

/// Complete recipient count, with only the first five candidates kept for compact layout.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct CompactRecipients {
    people: Vec<Participant>,
    total: usize,
}

impl CompactRecipients {
    pub(crate) fn from_envelope(envelope: Envelope) -> Option<Self> {
        if envelope.incomplete { return None; }
        let groups = &envelope.groups[3..];
        let total = groups.iter().map(Vec::len).sum();
        if total == 0 || groups.iter().flatten().any(|p| p.address.is_empty()) { return None; }
        let people = envelope.groups.into_iter().skip(3).flatten().take(COMPACT_NAMES).collect();
        Some(Self { people, total })
    }

    pub(crate) fn from_header(block: crate::sync::HeaderBlock<'_>) -> Option<Self> {
        let mut envelope = Envelope::default();
        if !crate::sync::disclose_envelope(block, 0b11_1000, 128, &mut envelope) { return None; }
        Self::from_envelope(envelope)
    }

    pub(crate) fn total(&self) -> usize { self.total }

    pub(crate) fn names<'a>(&'a self, show_names: bool, me: &'a str) -> impl Iterator<Item=&'a str> {
        self.people.iter().map(move |p| {
            if show_names && !p.name.trim().is_empty() && !reserved_recipient_name(&p.name, me)
                && crate::store::show_name(&p.name, &p.address) { p.name.as_str() }
            else { p.address.as_str() }
        })
    }
}

// Fold each scalar independently for the shipped self-labels. Expanding the
// ligature "ﬁ" into "FI" would confuse a personal name with the Welsh "fi".
fn reserved_recipient_name(name: &str, me: &str) -> bool {
    if name.is_ascii() && me.is_ascii() { return name.eq_ignore_ascii_case(me); }
    fn key(c: char) -> char {
        let mut upper = c.to_uppercase();
        let first = upper.next().unwrap();
        let unit = if upper.next().is_none() { first } else { c };
        unit.to_lowercase().next().unwrap()
    }
    name.chars().map(key).eq(me.chars().map(key))
}

#[cfg(feature = "legacy-ui")]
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

    #[cfg(feature = "legacy-ui")]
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
            // The details menu constructs Address(email, personal) and trims the personal.
            // A quote from an unpacked original (parse=false) instead preserves its spacing.
            SenderCopy::NameAndAddress => Some(name_and_address(offered.name?.trim_matches(kotlin_space), first.address)),
        }
    }
}

/// Date and available width use the same pixel coordinate system as the measured font.
#[cfg(feature = "legacy-ui")]
pub(crate) fn inline_date(width_px: i32, date_px: i32, font_px: f32, scale: f32) -> bool {
    reader_header::stui_reader_inline_date(width_px, date_px, -1, font_px, scale)
}

#[cfg(test)]
#[path = "reader_sender_draft_tests.rs"]
mod sender_draft_tests;

#[cfg(test)]
mod compact_name_tests {
    use super::*;
    #[cfg(feature = "legacy-ui")]
    #[test]
    fn long_envelope_keeps_the_full_count_at_all_widths() {
        let mut envelope = Envelope::default();
        for i in 0..9 {
            envelope.groups[3].push(Participant { address: format!("r{i}@example.invalid"), name: String::new() });
        }
        let summary = CompactRecipients::from_envelope(envelope).unwrap();
        let row = RecipientNames::collect(Some(&summary), false, "me");
        assert_eq!(row.names().len(), COMPACT_NAMES);
        for (width, expected) in [(1, (1, 8)), (120, (5, 4))] {
            assert_eq!(select_recipients(row.names().len(), row.total, width, 4,
                |badge, n| if badge { 10 } else { n * 10 }), Some(expected));
        }
    }

    #[test]
    fn reserved_personal_uses_the_current_translation_and_original_mailbox() {
        let mut envelope = Envelope::default();
        for name in ["МНЕ", "MÍ", "ME", "spoof@example.invalid"] {
            envelope.groups[3].push(Participant { address: "real@example.invalid".into(), name: name.into() });
        }
        let summary = CompactRecipients::from_envelope(envelope).unwrap();
        assert_eq!(summary.names(true, "мне").collect::<Vec<_>>(), ["real@example.invalid", "MÍ", "ME", "real@example.invalid"]);
        assert_eq!(summary.names(true, "mí").nth(1), Some("real@example.invalid"));
        assert!(reserved_recipient_name("Mİ", "mi"));
        assert!(!reserved_recipient_name("ﬁ", "fi"));
    }
}
