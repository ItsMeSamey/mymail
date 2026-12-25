//! Reply/forward source loading. Receipts authorize editor population; the
//! containing session applies the decoded payload before acknowledging it.
use alloc::string::String;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ComposeAction { Compose, Reply, ReplyAll, Forward, ForwardAsAttachment, EditDraft }

impl ComposeAction {
    pub fn requires_source(self) -> bool {
        matches!(self, Self::Reply | Self::ReplyAll | Self::Forward | Self::ForwardAsAttachment)
    }

    fn load_kind(self) -> LoadKind {
        match self {
            Self::ForwardAsAttachment => LoadKind::Metadata,
            Self::EditDraft => LoadKind::CompleteDraft,
            _ => LoadKind::Message,
        }
    }

    /// Resolve a launch before any source loader is started. Android retains
    /// the actual account, reference, recipient tokens, quote and editor state.
    /// Older snapshots predate the failure marker; their processed bit alone
    /// isn't evidence that reply recipients finished loading.
    pub fn launch_plan(
        requested: i32, external: bool, processed: bool, restoring: bool,
        has_failure_marker: bool, failed: bool,
    ) -> i32 {
        use ComposeAction::*;
        let action = match (external, requested) {
            (false, 1) => Reply,
            (false, 2) => ReplyAll,
            (false, 3) => Forward,
            (false, 4) => ForwardAsAttachment,
            (false, 5) => EditDraft,
            _ => Compose,
        };
        let mut plan = match action {
            Compose => 0,
            Reply => 1 | 8,
            ReplyAll => 2 | 8,
            Forward => 3 | 16,
            ForwardAsAttachment => 4 | 16,
            EditDraft => 5,
        };
        if !action.requires_source() { return plan; }
        if action.load_kind() == LoadKind::Metadata { plan |= 32; }
        if restoring && (failed || (processed && !has_failure_marker)) {
            plan |= 64;
        } else if !processed {
            plan |= 128;
        }
        plan
    }
}

/// Cross-platform source progress; Android and desktop differ only in how
/// they restore or initialize it. Desktop still owns generation tickets;
/// Android keeps its loaders, payloads and unchanged Bundle keys.
#[derive(Clone, Copy, Default)]
struct SourceProgress {
    processed: bool,
    failed: bool,
    continued: bool,
}

impl SourceProgress {
    fn applied(&mut self) {
        self.processed = true;
        self.failed = false;
    }

    fn continued(&mut self) {
        self.applied();
        self.continued = true;
    }

    fn pending(self, required: bool) -> bool { required && !self.processed }
    fn can_recover(self, required: bool) -> bool { required && self.failed }
    fn draft_pending(self, draft: bool) -> bool { draft && !self.processed }
}

/// Android publishes a copyable source state, with projections for rendering
/// and reading the old Bundle fields. Nothing references the activity or its
/// providers, and delivery advice cannot initiate mail or source I/O.
pub struct AndroidSource;

impl AndroidSource {
    const MODE: i32 = 7;
    const EDIT_DRAFT: i32 = 5;
    const REQUIRED: i32 = 8 | 16;
    const FAILED: i32 = 64;
    const LOAD: i32 = 128;
    const PROCESSED: i32 = 256;
    const CONTINUED: i32 = 512;
    const PENDING: i32 = 1024;
    const DRAFT_PENDING: i32 = 2048;
    const CAN_RECOVER: i32 = 4096;

    fn project(launch: i32, progress: SourceProgress) -> i32 {
        let required = Self::requires_source(launch);
        let mut state = launch & 63;
        if progress.processed { state |= Self::PROCESSED; }
        if progress.failed { state |= Self::FAILED; }
        if progress.continued { state |= Self::CONTINUED; }
        if progress.pending(required) { state |= Self::PENDING; }
        if progress.draft_pending(Self::is_draft(launch)) { state |= Self::DRAFT_PENDING; }
        if progress.can_recover(required) { state |= Self::CAN_RECOVER; }
        state
    }

    fn progress(state: i32) -> SourceProgress {
        SourceProgress {
            processed: state & Self::PROCESSED != 0,
            failed: state & Self::FAILED != 0,
            continued: state & Self::CONTINUED != 0,
        }
    }

    fn requires_source(state: i32) -> bool { state & Self::REQUIRED != 0 }
    fn is_draft(state: i32) -> bool { state & Self::MODE == Self::EDIT_DRAFT }

    pub fn launch(request: i32, external: bool, processed: bool, restoring: bool,
        marked: bool, failed: bool, continued: bool,
    ) -> i32 {
        let plan = ComposeAction::launch_plan(request, external, processed, restoring, marked, failed);
        let failed = plan & Self::FAILED != 0;
        let progress = SourceProgress { processed: processed && !failed, failed, continued };
        Self::project(plan, progress) | (plan & Self::LOAD)
    }

    pub fn transition(state: i32, event: i32) -> i32 {
        let mut progress = Self::progress(state);
        let required = Self::requires_source(state);
        match event {
            1 => progress.applied(),
            2 if required => progress.failed = true,
            3 if progress.can_recover(required) => progress.failed = false,
            4 if progress.can_recover(required) => {
                progress.continued();
                return Self::project(0, progress);
            }
            _ => return state,
        }
        Self::project(state, progress)
    }

    pub fn delivery<E>(state: i32, edit_quote: bool, result: Result<SourceReadiness, E>) -> Delivery<E> {
        Delivery::plan(Self::is_draft(state), Self::progress(state).processed, Self::requires_source(state),
            edit_quote, result)
    }
}

#[test]
fn android_source_snapshot_uses_the_same_durable_legacy_flags_and_guards() {
    use AndroidSource as S;
    // A legacy processed bit without a failure marker is not evidence that a
    // reply applied. Recovery must remain available and saving stays blocked.
    let legacy = S::launch(1, false, true, true, false, false, false);
    assert_eq!(legacy, 1 | 8 | S::FAILED | S::PENDING | S::CAN_RECOVER);
    let retry = S::transition(legacy, 3);
    assert_eq!(retry, 1 | 8 | S::PENDING);
    let failure = S::transition(retry, 2);
    assert_eq!(failure, legacy);
    assert_eq!(S::transition(failure, 4), S::PROCESSED | S::CONTINUED);
    assert_eq!(S::transition(retry, 4), retry);
    let processed = S::transition(retry, 1);
    assert_eq!(processed, S::launch(1, false, true, true, true, false, false));
    assert_eq!(processed, 1 | 8 | S::PROCESSED);
    assert_eq!(S::launch(4, false, false, false, false, false, false),
        4 | 16 | 32 | S::PENDING | S::LOAD);
    assert_eq!(S::launch(1, true, false, false, false, false, false), 0);
    assert_eq!(S::launch(0, false, true, true, true, false, true), S::PROCESSED | S::CONTINUED);
}

#[test]
fn android_draft_does_not_admit_incomplete_payload_or_reply_recovery() {
    use AndroidSource as S;
    let pending = S::launch(5, false, false, true, true, false, false);
    assert_eq!(pending, 5 | S::DRAFT_PENDING);
    assert_eq!(S::transition(pending, 4), pending);
    assert_eq!(S::delivery(pending, false, Err(())), Delivery::CloseDraft);
    let incomplete = Ok::<_, ()>(SourceReadiness { incomplete: true, decoded_draft_attachments: true });
    assert_eq!(S::delivery(pending, false, incomplete), Delivery::CloseDraft);
    assert_eq!(S::delivery(S::transition(pending, 1), false, incomplete), Delivery::RefreshDraftAttachments);
}

/// Projection for an already-admitted reply or forward, not a draft or a
/// mailto. Never replace typed subjects. Only replies inherit References.
pub struct SourceHeaders {
    pub seed_subject: bool,
    pub parent: bool,
    pub chain: bool,
}
impl SourceHeaders {
    pub fn new(reply: bool, vacant: bool, subject: bool, parent: bool) -> Self {
        Self { seed_subject: vacant && (!reply || subject), parent, chain: reply && parent }
    }
}

#[test]
fn ancestry_does_not_depend_on_an_edited_subject() {
    let reply = SourceHeaders::new(true, false, true, true);
    assert!(!reply.seed_subject && reply.parent && reply.chain);
    let forward = SourceHeaders::new(false, true, false, true);
    assert!(forward.seed_subject && forward.parent && !forward.chain);
    let empty = SourceHeaders::new(true, true, false, false);
    assert!(!empty.seed_subject && !empty.parent && !empty.chain);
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

/// One cold source callback, after the host has checked its owner. The error
/// stays with that host: Android retains its localized reason, the session its
/// typed failure. No document or editor contents are needed for admission.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Delivery<E> {
    Initialize,
    RefreshQuote,
    RefreshDraftAttachments,
    RejectDraftAttachments,
    CloseDraft,
    Failed { error: E, recover: bool },
}

impl<E> Delivery<E> {
    pub fn plan(draft: bool, processed: bool, required: bool, edit_quote: bool,
        result: Result<SourceReadiness, E>) -> Self {
        let ready = match result {
            Err(_) if draft && !processed => return Self::CloseDraft,
            Err(error) => return Self::Failed { error, recover: required && !processed },
            Ok(value) => value,
        };
        if !processed {
            if draft && (ready.incomplete || !ready.decoded_draft_attachments) {
                return Self::CloseDraft;
            }
            return Self::Initialize;
        }
        // Editing a quote uses the mounted body. A later draft download can
        // only replenish attachments, never overwrite the user's edited text.
        if !draft || edit_quote { Self::RefreshQuote }
        else if ready.decoded_draft_attachments { Self::RefreshDraftAttachments }
        else { Self::RejectDraftAttachments }
    }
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
    progress: SourceProgress,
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
        let progress = SourceProgress { processed: action == ComposeAction::Compose, ..Default::default() };
        Self { action, reference, progress, generation: 0,
            pending: None, applying: None, closed: false }
    }
    pub fn action(&self) -> ComposeAction { self.action }
    pub fn snapshot(&self) -> SourceSnapshot {
        SourceSnapshot { action: self.action, reference: self.reference.clone(),
            processed: self.progress.processed, failed: self.progress.failed,
            continued_without_source: self.progress.continued }
    }
    /// Restore into the same owner to invalidate its detached loader tickets.
    pub fn restore(&mut self, saved: SourceSnapshot) {
        self.retire();
        self.action = saved.action;
        self.reference = saved.reference;
        self.progress = SourceProgress { processed: saved.processed || saved.action == ComposeAction::Compose,
            failed: saved.failed, continued: saved.continued_without_source };
        self.closed = false;
    }
    pub fn reference(&self) -> Option<&SourceReference> { self.reference.as_ref() }
    pub fn processed(&self) -> bool { self.progress.processed }
    pub fn failed(&self) -> bool { self.progress.failed }
    pub fn closed(&self) -> bool { self.closed }
    pub fn continued_without_source(&self) -> bool { self.progress.continued }
    pub fn initializing_draft(&self) -> bool {
        self.progress.draft_pending(self.action == ComposeAction::EditDraft)
    }
    pub fn blocks_action(&self) -> bool {
        self.closed || self.initializing_draft() || self.progress.pending(self.action.requires_source())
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
            self.progress.failed = true;
            if self.initializing_draft() { self.closed = true; }
            return None;
        };
        self.progress.failed = false;
        let ticket = SourceTicket(self.generation);
        self.pending = Some(ticket);
        Some(SourceLoad { ticket, reference, kind: self.action.load_kind() })
    }
    pub fn receive(&mut self, ticket: SourceTicket,
        result: Result<SourceReadiness, SourceError>) -> SourceDisposition {
        if self.closed || self.pending != Some(ticket) { return SourceDisposition::Ignore; }
        self.pending = None;
        match Delivery::plan(self.action == ComposeAction::EditDraft, self.progress.processed,
            self.action.requires_source(), false, result) {
            Delivery::CloseDraft => {
                self.closed = true;
                SourceDisposition::CloseDraft
            }
            Delivery::Failed { error, recover } => {
                if recover { self.progress.failed = true; }
                SourceDisposition::Failed(error)
            }
            Delivery::RejectDraftAttachments => SourceDisposition::Failed(SourceError::Decode),
            Delivery::RefreshDraftAttachments => SourceDisposition::RefreshDraftAttachments,
            Delivery::RefreshQuote => SourceDisposition::RefreshQuote,
            Delivery::Initialize => {
                self.applying = Some(ticket);
                SourceDisposition::Initialize(self.action)
            }
        }
    }
    /// Only a successfully applied initial payload unblocks Save/Send. The
    /// orchestrator preserves existing user edits and computes its dirty state.
    pub fn acknowledge_initialization(&mut self, ticket: SourceTicket, success: bool) -> bool {
        if self.closed || self.applying != Some(ticket) { return false; }
        self.applying = None;
        if success {
            self.progress.applied();
        } else {
            self.progress.failed = true;
            if self.initializing_draft() { self.closed = true; }
        }
        true
    }
    /// Must be coordinated with removal of source-derived recipient tokens,
    /// quote, ancestry and internal attachments. User text, Bcc and external
    /// attachments remain. This is unavailable for a failed initial draft.
    pub fn continue_without_source(&mut self) -> bool {
        if self.closed || !self.progress.can_recover(self.action.requires_source()) { return false; }
        self.retire();
        self.action = ComposeAction::Compose;
        self.reference = None;
        self.progress.continued();
        true
    }
    /// Retiring an editor invalidates every outstanding source receipt.
    pub fn close(&mut self) { self.retire(); self.closed = true; }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn draft_admission_never_turns_a_reload_into_an_initial_write() {
        use Delivery::*;
        for incomplete in [false, true] {
            for decoded in [false, true] {
                let ready = Ok::<_, SourceError>(SourceReadiness { incomplete, decoded_draft_attachments: decoded });
                let initial = if !incomplete && decoded { Initialize } else { CloseDraft };
                assert_eq!(Delivery::plan(true, false, false, false, ready), initial);
                assert_eq!(Delivery::plan(true, false, false, true, ready), initial);
                assert_eq!(Delivery::plan(true, true, false, false, ready),
                    if decoded { RefreshDraftAttachments } else { RejectDraftAttachments });
                assert_eq!(Delivery::plan(true, true, false, true, ready), RefreshQuote);
                assert_eq!(Delivery::plan(false, false, true, false, ready), Initialize);
                assert_eq!(Delivery::plan(false, true, true, false, ready), RefreshQuote);
            }
        }
    }

    #[test]
    fn only_an_unprocessed_required_source_offers_recovery() {
        let error = SourceError::Unavailable;
        assert_eq!(Delivery::plan(true, false, false, false, Err(error)), Delivery::CloseDraft);
        for (draft, processed, required, recover) in [
            (false, false, true, true), (false, true, true, false),
            (true, true, false, false), (false, false, false, false),
        ] {
            assert_eq!(Delivery::plan(draft, processed, required, false, Err(error)),
                Delivery::Failed { error, recover });
        }
    }
}
