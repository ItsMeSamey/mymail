//! Editing state for a local unsent draft. Only its raw fields and key are persisted.
use super::recipients::complete_recipient_field;
use mail_backend::draft::{DraftFields, Field};
use smallthingz_native_ui::composer::{self, EditorField, RecipientEvent, RecipientFields};
use std::sync::atomic::{AtomicU64, Ordering};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DraftId(pub i64);
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Revision(pub i64);
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DraftKey {
    pub id: DraftId,
    pub revision: Revision,
}

// Detached receipts can outlive the editor that issued them, including an unsaved
// editor with no database identity yet. Session IDs stay entirely in-process.
static NEXT_SESSION: AtomicU64 = AtomicU64::new(1);
#[derive(Clone, Copy)]
pub struct SaveTicket {
    session: u64,
    edit: u64,
    base: Option<DraftKey>,
    request_read_receipt: bool,
}

// NativeComposer.Mode wire ordinals for the editor entries desktop actually offers.
// This describes the live editor, not a property of its fields or saved revision.
#[repr(u32)]
#[derive(Clone, Copy)]
enum EditorOrigin { Compose = 0, Reply = 1, Forward = 3, EditDraft = 5 }

pub struct DraftSession {
    origin: EditorOrigin,
    fields: DraftFields,
    key: Option<DraftKey>,
    rows: RecipientFields,
    to_from_reader: bool, // A focus hint, never stored or used for delivery.
    session: u64,
    edit: u64,
    saved_edit: u64,
    saved_request_read_receipt: bool,
    autosaved: bool,
}

impl DraftSession {
    pub fn new() -> Self { Self::unsaved(DraftFields::default()) }
    /// Initial contents are not a user edit or a previous storage revision.
    pub(crate) fn unsaved(fields: DraftFields) -> Self { Self::open(EditorOrigin::Compose, None, fields) }
    /// The reader has already confirmed these To addresses against the selected message.
    pub(crate) fn reply(fields: DraftFields) -> Self {
        let mut session = Self::open(EditorOrigin::Reply, None, fields);
        session.to_from_reader = !session.fields.to.is_empty();
        session
    }
    pub(crate) fn forward(fields: DraftFields) -> Self { Self::open(EditorOrigin::Forward, None, fields) }
    pub fn resume(key: DraftKey, fields: DraftFields) -> Self {
        Self::open(EditorOrigin::EditDraft, Some(key), fields)
    }

    fn open(origin: EditorOrigin, key: Option<DraftKey>, fields: DraftFields) -> Self {
        let rows = composer::recipient_fields(RecipientEvent::Leave, true, true,
            !fields.cc.is_empty(), !fields.bcc.is_empty());
        Self { origin, to_from_reader: false, saved_request_read_receipt: fields.request_read_receipt, fields, key, rows, session: NEXT_SESSION.fetch_add(1, Ordering::Relaxed), edit: 0, saved_edit: 0, autosaved: false }
    }

    pub(crate) fn title(&self) -> crate::catalog::StockLabel {
        use crate::catalog::StockLabel::{ComposeTitle, ForwardTitle, ReplyTitle};
        match composer::stui_mail_composer_project(4, self.origin as u32) {
            1 => ReplyTitle,
            3 => ForwardTitle,
            _ => ComposeTitle,
        }
    }

    /// Ignore a cleared, never-saved edit without changing the action that opened it.
    #[cfg(any(target_os = "linux", test))]
    pub(crate) fn reset_empty_unsaved(&mut self) {
        if self.key.is_none() && self.is_dirty() && self.fields.is_empty() {
            let requested = self.fields.request_read_receipt;
            *self = Self::open(self.origin, None, DraftFields::default());
            self.set_request_read_receipt(requested);
        }
    }

    /// A conflict copy has a new persisted identity and invalidates outstanding
    /// receipts, but the user is still in the editor opened by the same action.
    pub(super) fn accept_saved_copy(&mut self, key: DraftKey) {
        let mut copy = Self::open(self.origin, Some(key), std::mem::take(&mut self.fields));
        copy.to_from_reader = self.to_from_reader;
        *self = copy;
    }

    pub fn key(&self) -> Option<DraftKey> { self.key }
    pub fn fields(&self) -> &DraftFields { &self.fields }
    pub fn is_dirty(&self) -> bool { self.edit != self.saved_edit }

    /// The receipt option is not a text edit. Toggling it alone must not
    /// schedule an automatic save, but explicit Save must retain the choice.
    pub fn set_request_read_receipt(&mut self, requested: bool) -> bool {
        std::mem::replace(&mut self.fields.request_read_receipt, requested) != requested
    }
    pub(super) fn receipt_changed(&self) -> bool {
        self.fields.request_read_receipt != self.saved_request_read_receipt
    }

    /// Disposition of the persisted revision, independent of subsequent editor changes.
    pub(crate) fn was_autosaved(&self) -> bool { self.autosaved }
    pub(crate) fn set_autosaved(&mut self, autosaved: bool) { self.autosaved = autosaved; }

    /// Called on user/programmatic text changes, not on focus or layout events.
    pub fn set(&mut self, field: Field, value: String) {
        let text = self.fields.get_mut(field);
        if *text == value { return; }
        if field == Field::To { self.to_from_reader = false; }
        if !value.is_empty() {
            match field {
                Field::Cc => self.rows.cc = true,
                Field::Bcc => self.rows.bcc = true,
                _ => (),
            }
        }
        *text = value;
        self.edit = self.edit.checked_add(1).expect("draft edit counter exhausted");
    }

    pub fn recipient_fields(&self) -> &RecipientFields { &self.rows }
    #[cfg(any(target_os = "windows", test))]
    pub fn update_recipient_fields(&mut self, event: RecipientEvent, cc_content: bool, bcc_content: bool) -> bool {
        let rows = composer::recipient_fields(event, self.rows.cc, self.rows.bcc, cc_content, bcc_content);
        let changed = rows != self.rows;
        self.rows = rows;
        changed
    }

    /// Desktop drafts retain raw To text. Advance only when the whole field
    /// reads as complete recipients; leave a pending fragment ready to edit.
    pub fn focus(&self) -> Field {
        let added = self.to_from_reader || complete_recipient_field(&self.fields.to);
        match composer::editor_focus(added, !self.fields.subject.is_empty()) {
            EditorField::To => Field::To,
            EditorField::Subject => Field::Subject,
            EditorField::Body => Field::Body,
        }
    }

    /// Capture beside the field snapshot, before dispatching a write. The store is
    /// a single writer; do not dispatch a second insert before the first returns.
    pub fn save_ticket(&self) -> SaveTicket {
        SaveTicket { session: self.session, edit: self.edit, base: self.key, request_read_receipt: self.fields.request_read_receipt }
    }

    /// Accept only the next revision of the same draft. A successful older write
    /// advances the database key but must not clear edits made since dispatch.
    pub fn acknowledge_saved(&mut self, ticket: SaveTicket, key: DraftKey) -> bool {
        if ticket.session != self.session || ticket.base != self.key { return false; }
        let next = match self.key {
            None => key.id.0 > 0 && key.revision == Revision(1),
            Some(base) => base.id == key.id && base.revision.0.checked_add(1) == Some(key.revision.0),
        };
        if next {
            self.key = Some(key);
            self.saved_edit = ticket.edit;
            self.saved_request_read_receipt = ticket.request_read_receipt;
        }
        next
    }

    /// Synchronous write of the current fields. For a detached write use its ticket.
    pub fn mark_saved(&mut self, key: DraftKey) -> bool {
        self.acknowledge_saved(self.save_ticket(), key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn key(id: i64, rev: i64) -> DraftKey {
        DraftKey { id: DraftId(id), revision: Revision(rev) }
    }

    #[test]
    fn title_tracks_editor_origin_not_recipients_subject_thread_or_storage_key() {
        use crate::catalog::StockLabel::{ComposeTitle, ReplyTitle};
        let fields = mail_backend::draft::mailto::parse(
            "mailto:sender@example.invalid?subject=Re%3A%20Letter&in-reply-to=%3Coriginal%40id%3E"
        ).unwrap();
        assert!(fields.in_reply_to.is_some());
        assert!(matches!(DraftSession::new().title(), ComposeTitle));
        assert!(matches!(DraftSession::unsaved(fields.clone()).title(), ComposeTitle));
        let mut reply = DraftSession::reply(fields.clone());
        assert!(matches!(reply.title(), ReplyTitle));
        assert!(!reply.is_dirty() && reply.key().is_none());
        assert!(reply.mark_saved(key(42, 1)));
        reply.reset_empty_unsaved();
        assert!(matches!(reply.title(), ReplyTitle));
        assert_eq!(reply.key(), Some(key(42, 1)));
        let restored = DraftSession::resume(reply.key().unwrap(), reply.fields().clone());
        assert!(matches!(restored.title(), ComposeTitle));
        assert_eq!(restored.fields(), &fields);

        let mut cleared = DraftSession::reply(DraftFields { to: "sender@example.invalid".into(), ..Default::default() });
        let old = cleared.save_ticket();
        cleared.set(Field::To, String::new());
        cleared.reset_empty_unsaved();
        assert!(matches!(cleared.title(), ReplyTitle));
        assert!(cleared.fields().is_empty() && !cleared.is_dirty() && cleared.key().is_none());
        assert!(!cleared.acknowledge_saved(old, key(43, 1)));
    }

    #[test]
    fn unfinished_text_and_hidden_rows_survive_edit_resume() {
        let mut edit = DraftSession::new();
        assert!(!edit.is_dirty());
        edit.update_recipient_fields(RecipientEvent::Expand, false, false);
        assert!(edit.recipient_fields().bcc);
        assert!(!edit.is_dirty());
        edit.set(Field::To, "  未完 <jo@".into());
        edit.set(Field::Cc, "  ".into());
        edit.set(Field::Body, "👩‍💻\0\r\nline  ".into());
        edit.update_recipient_fields(RecipientEvent::Leave, true, false);
        assert_eq!(edit.recipient_fields(), &RecipientFields { cc: true, bcc: false });
        assert_eq!(edit.focus(), Field::To);
        assert!(edit.mark_saved(key(17, 1)));
        let mut resumed = DraftSession::resume(key(17, 1), edit.fields().clone());
        assert_eq!(resumed.recipient_fields(), edit.recipient_fields());
        assert_eq!(resumed.fields().get(Field::To), "  未完 <jo@");
        assert_eq!(resumed.fields().get(Field::Body), "👩‍💻\0\r\nline  ");
        resumed.set(Field::Cc, "  ".into());
        assert!(!resumed.is_dirty());
    }

    #[test]
    fn reply_to_only_edits_keep_partial_text_through_detached_save_and_resume() {
        let mut edit = DraftSession::new();
        let partial = "  Réponses <rép@";
        edit.set(Field::ReplyTo, partial.into());
        edit.reset_empty_unsaved();
        assert!(edit.is_dirty());
        assert_eq!(edit.focus(), Field::To);
        assert!(!edit.recipient_fields().cc && !edit.recipient_fields().bcc);
        assert!(edit.fields().to.is_empty() && edit.fields().in_reply_to.is_none());

        let ticket = edit.save_ticket();
        let saved = edit.fields().clone();
        let complete = "  Réponses <rép@example.invalid>  ";
        edit.set(Field::ReplyTo, complete.into());
        assert!(edit.acknowledge_saved(ticket, key(19, 1)));
        assert!(edit.is_dirty());
        assert_eq!(edit.fields().reply_to, complete);
        assert!(edit.mark_saved(key(19, 2)));
        let mut resumed = DraftSession::resume(key(19, 1), saved);
        assert_eq!(resumed.fields().reply_to, partial);
        assert_eq!(resumed.focus(), Field::To);
        resumed.set(Field::ReplyTo, partial.into());
        assert!(!resumed.is_dirty());
        resumed.set(Field::ReplyTo, String::new());
        assert!(resumed.is_dirty() && resumed.fields().is_empty());
    }

    #[test]
    fn a_detached_save_acknowledges_its_receipt_snapshot_not_the_live_choice() {
        let mut session = DraftSession::new();
        session.set(Field::Body, "Unsent".into());
        assert!(session.set_request_read_receipt(true));
        assert!(!session.set_request_read_receipt(true));
        let ticket = session.save_ticket();
        session.set_request_read_receipt(false);
        assert!(session.acknowledge_saved(ticket, key(9, 1)));
        assert!(!session.is_dirty());
        assert!(!session.fields().request_read_receipt);
        assert!(session.receipt_changed());
        let current = session.save_ticket();
        assert!(!session.acknowledge_saved(current, key(9, 3)));
        assert!(session.receipt_changed());
        assert!(session.acknowledge_saved(current, key(9, 2)));
        assert!(!session.receipt_changed());
    }

    #[test]
    fn persisted_autosave_disposition_is_independent_of_dirty_text() {
        let mut edit = DraftSession::resume(key(4, 1), DraftFields::default());
        assert!(!edit.was_autosaved());
        edit.set_autosaved(true);
        assert!(!edit.is_dirty());
        edit.set(Field::Subject, "edit".into());
        assert!(edit.was_autosaved());
        edit.set_autosaved(false);
        assert!(edit.is_dirty());
    }

    #[test]
    fn complete_mailbox_advances_focus_without_reformatting() {
        let mut edit = DraftSession::new();
        edit.set(Field::To, " \"last, first\"@example.org ".into());
        assert_eq!(edit.focus(), Field::Subject);
        edit.set(Field::Subject, "subject".into());
        assert_eq!(edit.focus(), Field::Body);
        assert_eq!(edit.fields().to, " \"last, first\"@example.org ");
    }

    #[test]
    fn resumed_focus_uses_the_whole_to_field_and_preserves_raw_draft_text() {
        for (to, subject, focus) in [
            ("Équipe <one@example.org>", "", Field::Subject),
            (r#""West, team" <one@example.org>, two@example.org"#, " ", Field::Body),
            (r#"First <"left,right"@example.org>; Équipe <two@example.org>"#, "Note", Field::Body),
            (r#""left,right"@example.org; two@example.org"#, "Note", Field::To),
            ("one@example.org, Équipe <two@", "Note", Field::To),
            ("Équipe <one@example.org> unfinished", "", Field::To),
            ("one@example.org;", "Note", Field::To),
            ("", "Note", Field::To),
        ] {
            let fields = DraftFields {
                to: to.into(), cc: "copy@example.org".into(), bcc: "hidden@example.org".into(),
                subject: subject.into(), body: "Unsent".into(), ..Default::default()
            };
            let saved = key(19, 4);
            let session = DraftSession::resume(saved, fields.clone());
            assert_eq!(session.focus(), focus, "{to:?}");
            assert_eq!(session.key(), Some(saved));
            assert_eq!(session.fields(), &fields);
            assert!(!session.is_dirty());
        }
    }

    #[test]
    fn late_writes_advance_storage_revision_without_losing_newer_edits() {
        let mut edit = DraftSession::new();
        edit.set(Field::Subject, "before".into());
        let before = edit.save_ticket();
        let foreign = DraftSession::new().save_ticket();
        edit.set(Field::Subject, "after".into());
        assert!(!edit.acknowledge_saved(foreign, key(5, 1)));
        assert!(edit.acknowledge_saved(before, key(5, 1)));
        assert!(!edit.acknowledge_saved(before, key(5, 1)));
        assert!(!edit.mark_saved(key(6, 2)));
        assert!(!edit.mark_saved(key(5, 3)));
        assert_eq!(edit.key(), Some(key(5, 1)));
        assert!(edit.is_dirty());
        assert!(edit.mark_saved(key(5, 2)));
        assert!(!edit.is_dirty());
        assert_eq!(edit.fields().subject, "after");
    }
}
