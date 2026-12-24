//! Presentation fields from the account database. Dates stay in epoch
//! milliseconds; each host formats them in its own locale and time zone.
use super::{list_title, MessageRow};
use crate::reader_envelope::Participant;
#[cfg(feature = "legacy-ui")]
use smallthingz_native_ui::mail::{desktop_details::compact_sender, inbox_row as sdk};
use std::borrow::Cow;

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct RowMeta {
    pub sender: String,
    pub address: String,
    pub(crate) missing_sender: bool,
    // Absent: incoming or unverified. Empty: a verified outgoing row with no To.
    pub(crate) recipients: Option<Box<[Participant]>>,
    pub timestamp_ms: Option<i64>,
    pub read: Option<bool>,
    pub starred: Option<bool>,
    pub has_attachments: bool,
    pub(crate) status: RowStatus,
    pub preview: String,
    pub(crate) encrypted_preview: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) enum RowStatus { #[default] None, Answered, Forwarded, Both }

impl RowStatus {
    fn from_pair(answered: bool, forwarded: bool) -> Self {
        match (answered, forwarded) {
            (false, false) => Self::None, (true, false) => Self::Answered,
            (false, true) => Self::Forwarded, (true, true) => Self::Both,
        }
    }

    pub(super) fn from_source(flags: u8) -> Self {
        Self::from_pair(flags & crate::sync::REPLIED != 0, flags & crate::sync::PASSED != 0)
    }

    pub(crate) fn from_plan(plan: u32) -> Self {
        // The shared projection packs the status-icon index into low-word bits 3–4.
        Self::from_pair(plan & (1 << 3) != 0, plan & (1 << 4) != 0)
    }

    #[cfg(feature = "legacy-ui")]
    fn input_flags(self) -> u32 {
        match self {
            Self::None => 0, Self::Answered => sdk::ANSWERED, Self::Forwarded => sdk::FORWARDED,
            Self::Both => sdk::ANSWERED | sdk::FORWARDED,
        }
    }
}

/// Stock Inbox preview-lines choices. Zero hides the excerpt, not the secondary lead.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct PreviewLines(u8);

impl PreviewLines {
    pub(crate) const fn new(lines: u8) -> Option<Self> {
        if lines <= 6 { Some(Self(lines)) } else { None }
    }

    pub(crate) const fn get(self) -> u8 { self.0 }
}

impl Default for PreviewLines {
    fn default() -> Self { Self(2) }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct InboxAppearance {
    pub(crate) show_correspondent_names: bool,
    pub(crate) sender_first: bool,
    pub(crate) preview_lines: PreviewLines,
    pub(crate) date_format: crate::calendar::InboxDateFormat,
}

impl Default for InboxAppearance {
    fn default() -> Self {
        Self { show_correspondent_names: true, sender_first: false, preview_lines: Default::default(), date_format: Default::default() }
    }
}

pub(crate) struct InboxPresentation<'a> {
    pub(crate) subject: Cow<'a, str>,
    pub(crate) sender: Cow<'a, str>,
    pub(crate) separator: &'static str,
    pub(crate) excerpt: &'a str,
    pub(crate) plan: u32,
    pub(crate) lines: i32,
}

#[cfg(feature = "legacy-ui")]
impl<'a> InboxPresentation<'a> {
    fn ordered_lines(&self) -> (&str, &str) {
        if self.plan & sdk::SENDER_TITLE != 0 {
            (&self.sender, &self.subject)
        } else {
            (&self.subject, &self.sender)
        }
    }

    pub(crate) fn headline(&self) -> &str { self.ordered_lines().0 }
    pub(crate) fn summary_lead(&self) -> &str { self.ordered_lines().1 }

    /// The accessible name includes the full headline, independently of visual clipping.
    pub(crate) fn spoken_summary(&self) -> (&str, &str) {
        let (headline, lead) = self.ordered_lines();
        let excerpt = if self.excerpt == headline || self.excerpt == lead { "" } else { self.excerpt };
        (if lead == headline { "" } else { lead }, excerpt)
    }
}

#[cfg(feature = "legacy-ui")]
fn inbox_name<'a>(name: &'a str, address: &'a str) -> Cow<'a, str> {
    if name.trim().is_empty() { compact_sender("", address) } else { compact_sender(name, "") }
}

/// Admit only original From tuples for which the compact display keeps both complete names.
pub(super) fn checked_sender_key(data: &[u8], names: bool) -> Option<String> {
    if data.contains(&0) { return None; }
    let first = first_packed(data);
    let person = typed_first_packed(data)?;
    let (email,label) = packed_tuple(first);
    let raw_name = std::str::from_utf8(label).ok()?;
    let raw_address = std::str::from_utf8(email).ok()?;
    let expected = if raw_name.is_empty() || spoof_name(raw_name) {
        raw_address
    } else { raw_name };
    // A stored sort key must already be the exact trimmed display string.
    // Directional controls would be escaped by the legacy renderer.
    let display = |value: &str| value.trim().len() == value.len() && !value.contains(|c|
        matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'));
    let named = if person.name.trim().is_empty() { &person.address } else { &person.name };
    if named.trim() != expected || person.address.trim() != raw_address || !display(expected) || !display(raw_address) {
        return None;
    }
    Some(if names { expected } else { raw_address }.to_owned())
}

pub(super) fn single_line_subject(raw: &str) -> Cow<'_, str> {
    let line_break = |c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}');
    if !raw.contains(line_break) { return Cow::Borrowed(raw); }

    // Fold each control run to a space unless adjacent whitespace already
    // separates the text. Preserve ordinary spacing, including at the edges.
    let mut inline = String::with_capacity(raw.len());
    let mut pending = false;
    for c in raw.chars() {
        if line_break(c) { pending = true; continue; }
        if pending && !c.is_whitespace() && !inline.ends_with(char::is_whitespace) {
            inline.push(' ');
        }
        pending = false;
        inline.push(c);
    }
    if pending && !inline.ends_with(char::is_whitespace) { inline.push(' '); }
    Cow::Owned(inline)
}

impl MessageRow {
    pub(crate) fn display_subject<'a>(&'a self, no_subject: &'a str) -> Cow<'a, str> {
        if self.1.is_empty() { Cow::Borrowed(no_subject) } else { single_line_subject(&self.1) }
    }

    #[cfg(all(test, feature = "legacy-ui"))]
    pub(crate) fn inbox_presentation<'a>(&'a self, no_subject: &'a str, to: &str, unknown: &'a str, selected: bool) -> InboxPresentation<'a> {
        self.inbox_presentation_with(no_subject, to, unknown, "", crate::catalog::StockLabel::EncryptedPreview.label(&[]),
            selected, InboxAppearance::default())
    }

    #[cfg(feature = "legacy-ui")]
    pub(crate) fn inbox_presentation_with<'a>(
        &'a self, no_subject: &'a str, to: &str, unknown_recipient: &'a str, unknown_sender: &'a str,
        encrypted_preview: &'a str, selected: bool, appearance: InboxAppearance,
    ) -> InboxPresentation<'a> {
        let meta = &self.2;
        // Both hosts paint and announce the same correspondent. The reader keeps its From tuple.
        let names = appearance.show_correspondent_names;
        let sender = match meta.recipients.as_deref() {
            Some([]) => Cow::Borrowed(unknown_recipient),
            Some(people) => {
                let mut text = to.to_owned();
                text.push(' ');
                for (i, person) in people.iter().enumerate() {
                    if i != 0 { text.push(','); }
                    text.push_str(&inbox_name(if names { &person.name } else { "" }, &person.address));
                }
                Cow::Owned(text)
            }
            None if meta.missing_sender => Cow::Borrowed(unknown_sender),
            None if names => inbox_name(&meta.sender, &meta.address),
            None if meta.address.is_empty() => Cow::Borrowed(unknown_sender),
            None => inbox_name("", &meta.address),
        };
        let excerpt = meta.preview.trim();
        let mut flags = meta.status.input_flags();
        if meta.read != Some(false) { flags |= sdk::READ; }
        if selected { flags |= sdk::SELECTED; }
        if meta.starred == Some(true) { flags |= sdk::STARRED; }
        if meta.has_attachments { flags |= sdk::ATTACHMENTS; }
        if !self.1.is_empty() { flags |= sdk::HAS_SUBJECT; }
        if meta.encrypted_preview { flags |= sdk::ENCRYPTED; } else if !excerpt.is_empty() { flags |= sdk::HAS_PREVIEW; }
        if appearance.sender_first { flags |= sdk::SENDER_FIRST; }
        let projection = sdk::stui_mail_inbox_row_v1_project(flags, 1, i32::from(appearance.preview_lines.get()));
        let plan = projection as u32;
        let append = plan & sdk::APPEND_EXCERPT != 0;
        let sender = if plan & sdk::SENDER_TITLE != 0 && sender.is_empty() && meta.recipients.is_none() {
            Cow::Borrowed(unknown_sender)
        } else { sender };
        let mut view = InboxPresentation {
            subject: if plan & sdk::NO_SUBJECT != 0 { Cow::Borrowed(no_subject) } else { single_line_subject(&self.1) },
            separator: "",
            sender,
            excerpt: if !append { "" } else if plan & sdk::ENCRYPTED_PREVIEW != 0 { encrypted_preview } else { excerpt },
            plan,
            lines: (projection >> 32) as i32,
        };
        if append && !view.summary_lead().is_empty() { view.separator = " – "; }
        view
    }
}

// Validate the original tuple, not a truncated or normalized display string.
// Typical mailboxes need no temporary heap allocation for the shared UTF-16 grammar.
fn valid_mailbox(email: &[u8]) -> bool {
    use mail_backend::mailbox::{parse, Config};
    let Ok(text) = std::str::from_utf8(email) else { return false };
    if text.contains(|c: char| (c.is_control() && c != '\t') || matches!(c, '\u{2028}' | '\u{2029}')) { return false; }
    let mut short = [0u16; 128];
    let long;
    let units: &[u16] = if text.len() <= short.len() {
        let mut n = 0;
        for unit in text.encode_utf16() { short[n] = unit; n += 1; }
        &short[..n]
    } else {
        long = text.encode_utf16().collect::<Vec<_>>();
        &long
    };
    parse(units, Config::RELAXED, |_, _, _| ()).is_ok()
}

fn spoof_name(name: &str) -> bool {
    name.as_bytes().windows(2).any(|w| w[1] == b'@' && w[0] != b'(')
}

pub(crate) fn show_name(name: &str, address: &str) -> bool {
    !name.eq_ignore_ascii_case(address) && !spoof_name(name)
}

pub(super) fn typed_author(email: &[u8], label: &[u8]) -> Option<crate::reader_envelope::Participant> {
    if email.len() > 4096 || label.len() > 4096 || !email.is_ascii() || !valid_mailbox(email) { return None; }
    let name = std::str::from_utf8(label).ok()?;
    if name.contains(|c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}')) { return None; }
    // In particular, preserve all source whitespace inside a quoted local part.
    let address = std::str::from_utf8(email).ok()?;
    Some(crate::reader_envelope::Participant {
        name: if show_name(name, address) { name.to_owned() } else { String::new() },
        address: address.to_owned(),
    })
}

// Address.pack records one mailbox per tuple. An embedded comma or angle pair is
// not an address-list delimiter. Unsupported tuples remain passive source text.
fn first_packed(group: &[u8]) -> &[u8] {
    mail_backend::message_domain::packed_address::records(group).next().unwrap_or_default()
}

fn packed_tuple(pair: &[u8]) -> (&[u8], &[u8]) {
    let (address, name) = mail_backend::message_domain::packed_address::fields(pair);
    (address, name.unwrap_or_default())
}

pub(super) fn typed_first_packed(group: &[u8]) -> Option<crate::reader_envelope::Participant> {
    let (email, name) = packed_tuple(first_packed(group));
    typed_author(email, name)
}

pub(super) fn packed_participant(pair: &[u8]) -> (String, String) {
    let (email, name) = packed_tuple(pair);
    if email.contains(&b'\t') || !valid_mailbox(email) { return (list_title(pair), String::new()); }
    let address = list_title(email);
    let name = list_title(name);
    let name = if show_name(&name, &address) { name } else { String::new() };
    (name, address)
}

impl RowMeta {
    pub(super) fn from_source(
        mirror: bool,
        sender: &[u8],
        preview: &[u8],
        timestamp_ms: Option<i64>,
        read: Option<bool>,
        starred: Option<bool>,
    ) -> Self {
        let (mut sender, address) = if sender.is_empty() || sender.contains(&0) {
            (String::new(), String::new())
        } else if mirror {
            // An old mirror flattened encoded words before retaining From; a display
            // name can contain the same punctuation as multiple apparent mailboxes.
            (list_title(sender), String::new())
        } else {
            packed_participant(first_packed(sender))
        };
        if sender.is_empty() { sender.clone_from(&address); }
        let preview = list_title(preview);
        Self { sender, address, timestamp_ms, read, starred, preview, ..Self::default() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn inbox_summary_preserves_literal_spans_and_only_deduplicates_whole_spoken_fields() {
        for (sender, excerpt, spoken) in [
            ("<A & B> – 📬", "📬 – <A & B>", ("<A & B> – 📬", "📬 – <A & B>")),
            ("Topic", "Topic", ("", "")),
            ("Topic", "Topic again", ("", "Topic again")),
            ("Name", "Name", ("Name", "")),
            ("Name", "Topic", ("Name", "")),
        ] {
            let row = MessageRow(1, "Topic".into(), RowMeta {
                sender: sender.into(), preview: excerpt.into(), read: Some(false), starred: Some(true),
                ..RowMeta::default()
            });
            let view = row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", true);
            assert_eq!((view.sender.as_ref(), view.separator, view.excerpt), (sender, " – ", excerpt));
            assert_eq!(view.spoken_summary(), spoken);
            let expected = sdk::BOLD | sdk::SELECT | sdk::FILLED_STAR | sdk::APPEND_EXCERPT;
            assert_eq!(view.plan & expected, expected);
            assert_eq!(view.lines, 2);
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn sender_above_subject_changes_the_projected_text_roles_not_the_message() {
        for (from, to, subject, preview, title, lead, spoken) in [
            ("Élodie", None, "Topic", "Next", "Élodie", "Topic", ("Topic", "Next")),
            ("Élodie", None, "", "Next", "Élodie", "(no subject)", ("(no subject)", "Next")),
            ("", None, "", "", "<Unknown Sender>", "(no subject)", ("(no subject)", "")),
            ("", None, "Topic", "Topic", "<Unknown Sender>", "Topic", ("Topic", "")),
            ("opaque, author", None, "Topic", "", "opaque, author", "Topic", ("Topic", "")),
            ("Actual From", Some(""), "Topic", "Next", "<Unknown Recipient>", "Topic", ("Topic", "Next")),
            ("Actual From", Some("A, B"), "Topic", "Next", "To: A, B", "Topic", ("Topic", "Next")),
            ("Same", None, "Same", "Same", "Same", "Same", ("", "")),
            ("Sender", None, "Topic", "Sender", "Sender", "Topic", ("Topic", "")),
            ("Sender", None, "One\r\nTwo", "More", "Sender", "One Two", ("One Two", "More")),
        ] {
            let row = MessageRow(42, subject.into(), RowMeta {
                sender: from.into(), recipients: to.map(|s| if s.is_empty() { Box::default() } else {
                    vec![Participant { name: s.into(), address: "group@example.org".into() }].into_boxed_slice()
                }), preview: preview.into(), ..Default::default()
            });
            for selected in [false, true] {
                let old = row.inbox_presentation("(no subject)", "To:", "<Unknown Recipient>", selected);
                let order = |sender_first| row.inbox_presentation_with("(no subject)", "To:", "<Unknown Recipient>",
                    "<Unknown Sender>", "", selected, InboxAppearance { sender_first, ..Default::default() });
                let unchanged = order(false);
                assert_eq!((unchanged.headline(), unchanged.summary_lead(), unchanged.spoken_summary(), unchanged.plan),
                    (old.subject.as_ref(), old.sender.as_ref(), old.spoken_summary(), old.plan));
                let view = order(true);
                assert_eq!(view.plan ^ old.plan, sdk::SENDER_TITLE);
                assert_eq!((view.headline(), view.summary_lead(), view.spoken_summary()), (title, lead, spoken));
                assert_eq!((view.separator, view.excerpt), (if preview.is_empty() { "" } else { " – " }, preview));
                assert_eq!(view.lines, old.lines);
            }
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn preview_line_choices_gate_only_the_excerpt_and_keep_the_full_spoken_secondary_lead() {
        assert_eq!(InboxAppearance::default(), InboxAppearance { show_correspondent_names: true, sender_first: false, preview_lines: PreviewLines(2),
            date_format: crate::calendar::InboxDateFormat::Contextual });
        assert!((7..=u8::MAX).all(|n| PreviewLines::new(n).is_none()));
        let long = "تفاصيل 📨 ".repeat(80);
        for (sender, subject, excerpt) in [("", "", long.trim()), ("ريم", "Topic", "")] {
            let row = MessageRow(9, subject.into(), RowMeta {
                sender: sender.into(), preview: excerpt.into(), read: Some(false), starred: Some(true),
                has_attachments: true, status: RowStatus::Both, ..Default::default()
            });
            for sender_first in [false, true] {
                let project = |n| row.inbox_presentation_with("بلا موضوع", "إلى:", "<مستلم مجهول>", "<مرسل مجهول>", "", true,
                    InboxAppearance { sender_first, preview_lines: PreviewLines::new(n).unwrap(), ..Default::default() });
                let full = project(6);
                let expected_lead = if sender_first { full.subject.as_ref() } else { sender };
                assert_eq!(full.summary_lead(), expected_lead);
                for n in 0..=6 {
                    let view = project(n);
                    let visible = n != 0 && !excerpt.is_empty();
                    assert_eq!(view.lines, i32::from(n.max(1)));
                    assert_eq!(view.plan & !sdk::APPEND_EXCERPT, full.plan & !sdk::APPEND_EXCERPT);
                    assert_eq!(view.plan & sdk::APPEND_EXCERPT != 0, visible);
                    assert_eq!(view.excerpt, if visible { excerpt } else { "" });
                    assert_eq!(view.separator, if visible && !expected_lead.is_empty() { " – " } else { "" });
                    assert_eq!(view.headline(), full.headline());
                    assert_eq!(view.spoken_summary(), (expected_lead, view.excerpt));
                }
            }
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn encrypted_placeholder_uses_only_the_mounted_locale_and_shared_excerpt_roles() {
        let row = MessageRow(7, "Encrypted subject".into(), RowMeta {
            sender: "Sender".into(), encrypted_preview: true, preview: "Never expose stale text".into(), ..Default::default()
        });
        for (ids, expected) in [(&["pt", "fr"][..], "*Chiffré*"), (&["ar"], "*مشفّرة*"), (&[], "*Encrypted*")] {
            let label = crate::catalog::StockLabel::EncryptedPreview.label(ids);
            assert_eq!(label, expected);
            for sender_first in [false, true] {
                for n in 0..=6 {
                    let view = row.inbox_presentation_with("No subject", "To:", "Unknown", "Unknown sender", label,
                        true, InboxAppearance { sender_first, preview_lines: PreviewLines::new(n).unwrap(), ..Default::default() });
                    assert_ne!(view.plan & sdk::ENCRYPTED_PREVIEW, 0);
                    assert_eq!(view.plan & sdk::APPEND_EXCERPT != 0, n != 0);
                    let excerpt = if n == 0 { "" } else { expected };
                    assert_eq!((view.excerpt, view.lines), (excerpt, i32::from(n.max(1))));
                    let (title, lead) = if sender_first { ("Sender", "Encrypted subject") } else { ("Encrypted subject", "Sender") };
                    assert_eq!((view.headline(), view.summary_lead(), view.spoken_summary()), (title, lead, (lead, excerpt)));
                }
            }
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn inbox_correspondent_matches_reader_text_before_visual_and_spoken_composition() {
        for (name, address, title, preview, expected, spoken, borrowed) in [
            ("ريم", "r@example.org", "Update", "שלום", "ريم", ("ريم", "שלום"), true),
            (" ", "r@example.org", "Update", "Next", "r@example.org", ("r@example.org", "Next"), true),
            ("A\u{202e}B", "r@example.org", "Update", "Next", r"A\u{202E}B", (r"A\u{202E}B", "Next"), false),
            ("A\u{2069}B", "", r"A\u{2069}B", "Next", r"A\u{2069}B", ("", "Next"), false),
            ("אב\u{200f}", "", "Update", r"אב\u{200F}", r"אב\u{200F}", (r"אב\u{200F}", ""), false),
        ] {
            let row = MessageRow(1, title.into(), RowMeta {
                sender: name.into(), address: address.into(), preview: preview.into(), ..Default::default()
            });
            let view = row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", false);
            assert_eq!((view.subject.as_ref(), view.sender.as_ref(), view.separator, view.excerpt),
                (title, expected, " – ", preview));
            assert_eq!(view.spoken_summary(), spoken);
            assert_eq!(matches!(view.sender, Cow::Borrowed(_)), borrowed);
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn inbox_summary_handles_missing_and_whitespace_only_fields() {
        for (address, preview, expected) in [
            (" a@example.org ", "   ", ("a@example.org", "", "")),
            ("", " excerpt ", ("", "", "excerpt")),
            ("", "", ("", "", "")),
        ] {
            let row = MessageRow(1, String::new(), RowMeta {
                sender: " ".into(), address: address.into(), preview: preview.into(), ..RowMeta::default()
            });
            let view = row.inbox_presentation("Aucun objet", "To:", "<Unknown Recipient>", false);
            assert_eq!(view.subject, "Aucun objet");
            assert_eq!((view.sender.as_ref(), view.separator, view.excerpt), expected);
            assert_eq!(view.plan & (sdk::BOLD | sdk::SELECT | sdk::FILLED_STAR), 0);
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn stored_inbox_rows_join_only_nonempty_summary_fields() {
        use crate::{store::{PageRequest, Store}, tests::Fixture};

        let fixture = Fixture::new();
        fixture.populate();
        fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list;
            ALTER TABLE messages ADD COLUMN preview;
            ALTER TABLE messages ADD COLUMN preview_type;
            INSERT INTO messages(id,folder_id,subject,deleted,empty,sender_list,preview,preview_type) VALUES
            (21,1,'Topic',0,0,'a@example.org;'||char(1)||'Author','Excerpt','text'),
            (22,1,'Topic',0,0,NULL,'Standalone','text'),
            (23,1,'Topic',0,0,'a@example.org',NULL,'none'),
            (24,1,'Topic',0,0,NULL,'Stale','encrypted'),
            (25,1,NULL,0,0,NULL,'No subject','text')");
        let rows = Store::open(&fixture.path()).unwrap().message_page(1, PageRequest::Newest).unwrap().rows;
        for (id, title, summary, spoken) in [
            (21, "Topic", "Author – Excerpt", ("Author", "Excerpt")),
            (22, "Topic", "Standalone", ("", "Standalone")),
            (23, "Topic", "a@example.org", ("a@example.org", "")),
            (24, "Topic", "", ("", "")),
            (25, "No subject", "No subject", ("", "")),
        ] {
            let row = rows.iter().find(|row| row.0 == id).unwrap();
            let view = row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", false);
            assert_eq!(view.subject, title);
            assert_eq!([view.sender.as_ref(), view.separator, view.excerpt].concat(), summary);
            assert_eq!(view.spoken_summary(), spoken);
        }
    }

    #[test]
    fn packed_first_sender_and_text_preview() {
        let meta = RowMeta::from_source(false,
            b"\"one,two\"@example.org;\x01Team, \"East\";\r\nOffice,\x01other@example.org;\x01Other",
            "One\u{2028}line".as_bytes(),
            Some(0),
            Some(false),
            Some(true),
        );
        assert_eq!(meta.sender, "Team, \"East\"; Office");
        assert_eq!(meta.address, "\"one,two\"@example.org");
        assert_eq!(meta.preview, "One line");
        assert_eq!((meta.timestamp_ms, meta.read, meta.starred), (Some(0), Some(false), Some(true)));
    }

    #[test]
    fn mirror_names_preserve_the_whole_source_without_claiming_an_address() {
        for from in [
            r#""Doe, A" <"one,two"@example.org>, b@example.org"#,
            "Support <first@example.org>, Named <author@example.org>",
            "Single <single@example.org>",
            "a@example.org",
        ] {
            let meta = RowMeta::from_source(true, from.as_bytes(), b"", None, None, None);
            assert_eq!(meta.sender, from);
            assert!(meta.address.is_empty());
        }
    }

    #[test]
    fn incomplete_or_nonpacked_table_text_never_invents_a_first_sender() {
        for data in [b"name <first@example.org>, other@example.org".as_slice(), b"apparent@example.org\0hidden"] {
            assert!(RowMeta::from_source(false, data, b"", None,None,None).address.is_empty());
        }
    }

    #[test]
    fn bare_or_spoofing_name_uses_actual_address() {
        for from in [
            b"a@example.org,\x01other@example.org;\x01Other".as_slice(),
            b"a@example.org;\x01wrong@example.org",
        ] {
            let meta = RowMeta::from_source(false, from, b"", None, None, None);
            assert_eq!(meta.sender, "a@example.org");
            assert_eq!(meta.address, meta.sender);
        }
    }
}
