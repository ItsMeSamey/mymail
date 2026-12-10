//! Storage-independent revision ownership for an unsent draft editor.
//!
//! The caller captures a ticket beside its field snapshot and performs storage
//! writes. This owner only accepts receipts; it never writes or sends messages.
use core::sync::atomic::{AtomicU64, Ordering};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DraftId(pub i64);
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Revision(pub i64);
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DraftKey {
    pub id: DraftId,
    pub revision: Revision,
}

// Detached receipts may outlive even a never-saved editor. Session identity is
// deliberately not persisted and must not be copied into a replacement editor.
static NEXT_SESSION: AtomicU64 = AtomicU64::new(1);

#[derive(Clone, Copy)]
pub struct SaveTicket {
    session: u64,
    edit: u64,
    base: Option<DraftKey>,
    request_read_receipt: bool,
}

pub struct DraftRevision {
    key: Option<DraftKey>,
    session: u64,
    edit: u64,
    saved_edit: u64,
    saved_request_read_receipt: bool,
    autosaved: bool,
}

/// Persisted editor bookkeeping, not authority for an outstanding write.
#[derive(Clone, Copy)]
pub struct DraftRevisionSnapshot {
    pub key: Option<DraftKey>,
    pub edit: u64,
    pub saved_edit: u64,
    pub saved_request_read_receipt: bool,
    pub autosaved: bool,
}

impl DraftRevision {
    pub fn snapshot(&self) -> DraftRevisionSnapshot {
        DraftRevisionSnapshot { key: self.key, edit: self.edit, saved_edit: self.saved_edit,
            saved_request_read_receipt: self.saved_request_read_receipt, autosaved: self.autosaved }
    }

    /// Detached receipts from the old owner cannot acknowledge the new editor.
    pub fn restore(saved: DraftRevisionSnapshot) -> Self {
        Self { key: saved.key, session: NEXT_SESSION.fetch_add(1, Ordering::Relaxed),
            edit: saved.edit, saved_edit: saved.saved_edit,
            saved_request_read_receipt: saved.saved_request_read_receipt, autosaved: saved.autosaved }
    }
    /// Initial/restored contents establish a baseline, not a user edit.
    pub fn new(key: Option<DraftKey>, request_read_receipt: bool) -> Self {
        Self {
            key,
            session: NEXT_SESSION.fetch_add(1, Ordering::Relaxed),
            edit: 0,
            saved_edit: 0,
            saved_request_read_receipt: request_read_receipt,
            autosaved: false,
        }
    }

    pub fn key(&self) -> Option<DraftKey> { self.key }
    pub fn is_dirty(&self) -> bool { self.edit != self.saved_edit }

    /// Call only for a changed content value, never focus/layout or receipt toggles.
    pub fn mark_edited(&mut self) {
        self.edit = self.edit.checked_add(1).expect("draft edit counter exhausted");
    }

    /// Receipt-only changes are retained by explicit save without scheduling an
    /// automatic content save.
    pub fn receipt_changed(&self, requested: bool) -> bool {
        requested != self.saved_request_read_receipt
    }

    pub fn was_autosaved(&self) -> bool { self.autosaved }
    pub fn set_autosaved(&mut self, autosaved: bool) { self.autosaved = autosaved; }

    /// Capture beside the field snapshot, before dispatching a write. The caller
    /// serializes writes, especially the initial insert of a new draft.
    pub fn save_ticket(&self, request_read_receipt: bool) -> SaveTicket {
        SaveTicket { session: self.session, edit: self.edit, base: self.key, request_read_receipt }
    }

    /// Accept only the next revision of this draft. An older successful write
    /// advances the key without acknowledging edits made since its snapshot.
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
}
