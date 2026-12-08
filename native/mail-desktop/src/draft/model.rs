//! Editing state for a local unsent draft. Only its raw fields and key are persisted.
use super::recipients::complete_recipient_field;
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

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Field { To, Cc, Bcc, Subject, Body }

#[derive(Default, Clone, PartialEq, Eq)]
pub struct DraftFields {
    pub to: String,
    pub cc: String,
    pub bcc: String,
    pub subject: String,
    pub body: String,
}

impl std::fmt::Debug for DraftFields {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("DraftFields").finish_non_exhaustive()
    }
}

impl DraftFields {
    pub(crate) fn is_empty(&self) -> bool {
        self.to.is_empty() && self.cc.is_empty() && self.bcc.is_empty() && self.subject.is_empty() && self.body.is_empty()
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

    fn get_mut(&mut self, field: Field) -> &mut String {
        match field {
            Field::To => &mut self.to,
            Field::Cc => &mut self.cc,
            Field::Bcc => &mut self.bcc,
            Field::Subject => &mut self.subject,
            Field::Body => &mut self.body,
        }
    }
}

// Detached receipts can outlive the editor that issued them, including an unsaved
// editor with no database identity yet. Session IDs stay entirely in-process.
static NEXT_SESSION: AtomicU64 = AtomicU64::new(1);
#[derive(Clone, Copy)]
pub struct SaveTicket {
    session: u64,
    edit: u64,
    base: Option<DraftKey>,
}

pub struct DraftSession {
    fields: DraftFields,
    key: Option<DraftKey>,
    rows: RecipientFields,
    session: u64,
    edit: u64,
    saved_edit: u64,
    autosaved: bool,
}

impl DraftSession {
    pub fn new() -> Self { Self::unsaved(DraftFields::default()) }
    /// Initial contents are not a user edit or a previous storage revision.
    pub(crate) fn unsaved(fields: DraftFields) -> Self { Self::open(None, fields) }
    pub fn resume(key: DraftKey, fields: DraftFields) -> Self {
        Self::open(Some(key), fields)
    }

    fn open(key: Option<DraftKey>, fields: DraftFields) -> Self {
        let rows = composer::recipient_fields(RecipientEvent::Leave, true, true,
            !fields.cc.is_empty(), !fields.bcc.is_empty());
        Self { fields, key, rows, session: NEXT_SESSION.fetch_add(1, Ordering::Relaxed), edit: 0, saved_edit: 0, autosaved: false }
    }

    pub fn key(&self) -> Option<DraftKey> { self.key }
    pub fn fields(&self) -> &DraftFields { &self.fields }
    pub fn is_dirty(&self) -> bool { self.edit != self.saved_edit }

    /// Disposition of the persisted revision, independent of subsequent editor changes.
    pub(crate) fn was_autosaved(&self) -> bool { self.autosaved }
    pub(crate) fn set_autosaved(&mut self, autosaved: bool) { self.autosaved = autosaved; }

    /// Called on user/programmatic text changes, not on focus or layout events.
    pub fn set(&mut self, field: Field, value: String) {
        let text = self.fields.get_mut(field);
        if *text == value { return; }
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
        let added = complete_recipient_field(&self.fields.to);
        match composer::editor_focus(added, !self.fields.subject.is_empty()) {
            EditorField::To => Field::To,
            EditorField::Subject => Field::Subject,
            EditorField::Body => Field::Body,
        }
    }

    /// Capture beside the field snapshot, before dispatching a write. The store is
    /// a single writer; do not dispatch a second insert before the first returns.
    pub fn save_ticket(&self) -> SaveTicket {
        SaveTicket { session: self.session, edit: self.edit, base: self.key }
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
                subject: subject.into(), body: "Unsent".into(),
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
