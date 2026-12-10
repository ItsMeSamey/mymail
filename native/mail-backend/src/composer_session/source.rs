//! Reply/forward source loading. Receipts authorize editor population; the
//! containing session applies the decoded payload before acknowledging it.
use alloc::string::String;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ComposeAction { Compose, Reply, ReplyAll, Forward, ForwardAsAttachment, EditDraft }

impl ComposeAction {
    pub fn requires_source(self) -> bool {
        matches!(self, Self::Reply | Self::ReplyAll | Self::Forward | Self::ForwardAsAttachment)
    }
}

#[derive(Clone, Eq, PartialEq)]
pub struct SourceReference {
    pub account_id: String,
    pub folder_id: i64,
    pub message_uid: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SourceTicket(u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LoadKind { Metadata, CompleteDraft, Message }
pub struct SourceLoad {
    pub ticket: SourceTicket,
    pub reference: SourceReference,
    pub kind: LoadKind,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SourceReadiness {
    pub incomplete: bool,
    pub decoded_draft_attachments: bool,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SourceError { Missing, Unavailable, Decode, Cancelled }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SourceDisposition {
    Ignore,
    Initialize(ComposeAction),
    RefreshQuote,
    RefreshDraftAttachments,
    Failed(SourceError),
    CloseDraft,
}

pub struct SourceSession {
    action: ComposeAction,
    reference: Option<SourceReference>,
    processed: bool,
    failed: bool,
    continued_without_source: bool,
    generation: u64,
    pending: Option<SourceTicket>,
    applying: Option<SourceTicket>,
    closed: bool,
}

/// Lifecycle restoration keeps processing status but never resurrects an old
/// asynchronous loader receipt. Decoded source data is retained separately.
#[derive(Clone)]
pub struct SourceSnapshot {
    pub action: ComposeAction,
    pub reference: Option<SourceReference>,
    pub processed: bool,
    pub failed: bool,
    pub continued_without_source: bool,
}

impl SourceSession {
    pub fn new(action: ComposeAction, reference: Option<SourceReference>) -> Self {
        Self { action, reference, processed: action == ComposeAction::Compose,
            failed: false, continued_without_source: false, generation: 0,
            pending: None, applying: None, closed: false }
    }
    pub fn action(&self) -> ComposeAction { self.action }
    pub fn snapshot(&self) -> SourceSnapshot {
        SourceSnapshot { action: self.action, reference: self.reference.clone(),
            processed: self.processed, failed: self.failed,
            continued_without_source: self.continued_without_source }
    }
    /// Restore into the same owner to invalidate its detached loader tickets.
    pub fn restore(&mut self, saved: SourceSnapshot) {
        self.retire();
        self.action = saved.action;
        self.reference = saved.reference;
        self.processed = saved.processed || saved.action == ComposeAction::Compose;
        self.failed = saved.failed;
        self.continued_without_source = saved.continued_without_source;
        self.closed = false;
    }
    pub fn reference(&self) -> Option<&SourceReference> { self.reference.as_ref() }
    pub fn processed(&self) -> bool { self.processed }
    pub fn failed(&self) -> bool { self.failed }
    pub fn closed(&self) -> bool { self.closed }
    pub fn continued_without_source(&self) -> bool { self.continued_without_source }
    pub fn initializing_draft(&self) -> bool {
        self.action == ComposeAction::EditDraft && !self.processed
    }
    pub fn blocks_action(&self) -> bool {
        self.closed || self.initializing_draft() || (self.action.requires_source() && !self.processed)
    }
    fn retire(&mut self) {
        self.generation = self.generation.checked_add(1).expect("source generation exhausted");
        self.pending = None;
        self.applying = None;
    }
    /// Retires the previous request, including a payload awaiting application.
    /// The caller cancels its corresponding loader; no I/O happens here.
    pub fn begin_load(&mut self) -> Option<SourceLoad> {
        if self.closed || self.action == ComposeAction::Compose { return None; }
        self.retire();
        let Some(reference) = self.reference.clone() else {
            self.failed = true;
            if self.initializing_draft() { self.closed = true; }
            return None;
        };
        self.failed = false;
        let ticket = SourceTicket(self.generation);
        self.pending = Some(ticket);
        Some(SourceLoad { ticket, reference, kind: match self.action {
            ComposeAction::ForwardAsAttachment => LoadKind::Metadata,
            ComposeAction::EditDraft => LoadKind::CompleteDraft,
            _ => LoadKind::Message,
        } })
    }
    pub fn receive(&mut self, ticket: SourceTicket,
        result: Result<SourceReadiness, SourceError>) -> SourceDisposition {
        if self.closed || self.pending != Some(ticket) { return SourceDisposition::Ignore; }
        self.pending = None;
        let readiness = match result {
            Ok(value) => value,
            Err(error) => {
                if self.initializing_draft() {
                    self.closed = true;
                    return SourceDisposition::CloseDraft;
                }
                if self.action.requires_source() && !self.processed { self.failed = true; }
                return SourceDisposition::Failed(error);
            }
        };
        if self.initializing_draft() &&
            (readiness.incomplete || !readiness.decoded_draft_attachments) {
            self.closed = true;
            return SourceDisposition::CloseDraft;
        }
        if self.processed {
            return if self.action == ComposeAction::EditDraft {
                if readiness.decoded_draft_attachments { SourceDisposition::RefreshDraftAttachments }
                else { SourceDisposition::Failed(SourceError::Decode) }
            } else { SourceDisposition::RefreshQuote };
        }
        self.applying = Some(ticket);
        SourceDisposition::Initialize(self.action)
    }
    /// Only a successfully applied initial payload unblocks Save/Send. The
    /// orchestrator preserves existing user edits and computes its dirty state.
    pub fn acknowledge_initialization(&mut self, ticket: SourceTicket, success: bool) -> bool {
        if self.closed || self.applying != Some(ticket) { return false; }
        self.applying = None;
        if success {
            self.processed = true;
            self.failed = false;
        } else {
            self.failed = true;
            if self.initializing_draft() { self.closed = true; }
        }
        true
    }
    /// Must be coordinated with removal of source-derived recipient tokens,
    /// quote, ancestry and internal attachments. User text, Bcc and external
    /// attachments remain. This is unavailable for a failed initial draft.
    pub fn continue_without_source(&mut self) -> bool {
        if self.closed || !self.failed || !self.action.requires_source() { return false; }
        self.retire();
        self.action = ComposeAction::Compose;
        self.reference = None;
        self.processed = true;
        self.failed = false;
        self.continued_without_source = true;
        true
    }
    /// Retiring an editor invalidates every outstanding source receipt.
    pub fn close(&mut self) { self.retire(); self.closed = true; }
}
