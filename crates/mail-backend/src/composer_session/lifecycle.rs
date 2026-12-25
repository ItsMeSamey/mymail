//! Composer operation coordination. Effects are requests to the owning application,
//! not permission to perform I/O. Every asynchronous completion carries its token.

use crate::composer_write::EditorProgress;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Request { Send, ExplicitSave, ImplicitSave }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Phase { Idle, RecoveringSend, ConfirmingSentFolder, PreparingSend, BuildingDraft, BuildingSend, SavingDraft, QueueingSend, RestoringOperation, Finished }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Operation(pub u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Effect {
    None, EmptySubject, SourceUnavailable, RecipientsUnresolved, ReplyToUnresolved,
    AttachmentsPending(Request), NoDraftFolder, CheckSendRecovery, ConfirmMissingSentFolder,
    PrepareSend, BuildDraft, BuildSend, SaveDraft, QueueSend, Finish,
    SaveFailed, QueueFailed, BuildFailed, RecoveryUnavailable, RetirePreparedSend,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Transition { pub operation: Option<Operation>, pub effect: Effect }
impl Transition {
    fn none() -> Self { Self { operation: None, effect: Effect::None } }
}
/// Authoritative snapshots must be refreshed before every resumed operation.
/// `send_recipients_ready` includes recipient/crypto validation; draft readiness
/// deliberately permits valid unfinished draft addresses supported by the owner.
#[derive(Clone, Copy, Debug)]
pub struct Guards {
    pub account_available: bool,
    pub initializing_draft: bool,
    pub source_ready: bool,
    pub subject_empty: bool,
    pub reply_to_ready: bool,
    pub send_recipients_ready: bool,
    pub draft_recipients_ready: bool,
    pub attachments_ready: bool,
    pub missing_draft_parts: bool,
    pub has_drafts_folder: bool,
    pub upload_sent_messages: bool,
    pub has_sent_folder: bool,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Completion {
    RecoveryChecked, SentFolderConfirmed, PreparationReady, PreparationFailed,
    BuildSucceeded, BuildCancelled, BuildFailed, SaveSucceeded, SaveFailed,
    QueueAccepted, QueueRejected,
}

/// Store alongside the account, draft revision and send-action identity. Restoring
/// a pending operation blocks new writes until its durable outcome is reconciled.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LifecycleSnapshot {
    pub dirty: bool,
    pub empty_subject_warned: bool,
    pub phase: Phase,
    pub next_operation: u64,
    pub finish_after_save: bool,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RestoredOutcome { NoWriteAccepted, DraftSaved, SendQueued }

pub struct Lifecycle {
    phase: Phase,
    next_operation: u64,
    active: Option<Operation>,
    edit: u64,
    saved_edit: u64,
    operation_edit: u64,
    progress: EditorProgress,
    prepared_send: bool,
}
impl Default for Lifecycle { fn default() -> Self { Self::new() } }
impl Lifecycle {
    pub fn new() -> Self {
        Self { phase: Phase::Idle, next_operation: 0, active: None, edit: 0,
            saved_edit: 0, operation_edit: 0, progress: EditorProgress::default(), prepared_send: false }
    }
    pub fn snapshot(&self) -> LifecycleSnapshot {
        LifecycleSnapshot { dirty: self.is_dirty(), empty_subject_warned: self.progress.subject_warned(),
            phase: self.phase, next_operation: self.next_operation, finish_after_save: self.progress.close_after_save() }
    }
    /// Does not emit effects or replay builders/writes. A non-idle saved phase
    /// requires explicit reconciliation against the application's durable owner.
    pub fn restore(snapshot: LifecycleSnapshot) -> Self {
        let mut value = Self::new();
        value.edit = u64::from(snapshot.dirty);
        value.progress.set_subject_warned(snapshot.empty_subject_warned);
        value.next_operation = snapshot.next_operation;
        value.progress.set_close_after_save(snapshot.finish_after_save);
        value.phase = match snapshot.phase {
            Phase::Idle => Phase::Idle,
            Phase::Finished => Phase::Finished,
            _ => Phase::RestoringOperation,
        };
        value
    }
    pub fn reconcile_restored(&mut self, outcome: RestoredOutcome) -> Transition {
        if self.phase != Phase::RestoringOperation { return Transition::none(); }
        match outcome {
            RestoredOutcome::NoWriteAccepted => self.end(Effect::None),
            // The persisted draft may precede the restored fields. Retain the
            // dirty bit until the caller verifies the actual field snapshot.
            RestoredOutcome::DraftSaved => self.end(Effect::None),
            RestoredOutcome::SendQueued => self.finish(),
        }
    }
    pub fn phase(&self) -> Phase { self.phase }
    pub fn active_operation(&self) -> Option<Operation> { self.active }
    pub fn is_busy(&self) -> bool { !matches!(self.phase, Phase::Idle | Phase::Finished) }
    pub fn is_dirty(&self) -> bool { self.edit != self.saved_edit }
    pub fn mark_edited(&mut self) { self.edit = self.edit.checked_add(1).expect("composer edit sequence exhausted"); }
    pub fn mark_loaded(&mut self) { self.saved_edit = self.edit; }
    pub fn request(&mut self, request: Request, guards: &Guards) -> Transition {
        if self.phase != Phase::Idle || !guards.account_available || guards.initializing_draft { return Transition::none(); }
        let explicit = request != Request::ImplicitSave;
        if !explicit && !crate::composer_navigation::implicit_save_allowed(
            self.is_dirty(), guards.account_available, guards.initializing_draft,
            guards.has_drafts_folder, guards.missing_draft_parts,
        ) { return Transition::none(); }
        if !guards.source_ready { return self.notice(if explicit { Effect::SourceUnavailable } else { Effect::None }); }
        if request == Request::Send {
            if self.progress.check_subject(guards.subject_empty) {
                return self.notice(Effect::EmptySubject);
            }
            if !guards.reply_to_ready { return self.notice(Effect::ReplyToUnresolved); }
            if !guards.send_recipients_ready { return self.notice(Effect::RecipientsUnresolved); }
        } else {
            if !guards.draft_recipients_ready { return self.notice(if explicit { Effect::RecipientsUnresolved } else { Effect::None }); }
            if !guards.has_drafts_folder { return self.notice(Effect::NoDraftFolder); }
        }
        if !guards.attachments_ready || guards.missing_draft_parts {
            return self.notice(if explicit { Effect::AttachmentsPending(request) } else { Effect::None });
        }
        self.next_operation = self.next_operation.checked_add(1).expect("composer operation sequence exhausted");
        self.active = Some(Operation(self.next_operation));
        self.operation_edit = self.edit;
        self.progress.set_close_after_save(request == Request::ExplicitSave);
        if request == Request::Send { self.step(Phase::RecoveringSend, Effect::CheckSendRecovery) }
        else { self.step(Phase::BuildingDraft, Effect::BuildDraft) }
    }
    /// Pause during configuration change, a provider subactivity, or an active
    /// operation must not race an implicit save against the retained owner.
    pub fn pause(&mut self, changing_configuration: bool, in_subactivity: bool, guards: &Guards) -> Transition {
        if changing_configuration || in_subactivity { Transition::none() }
        else { self.request(Request::ImplicitSave, guards) }
    }
    pub fn completion(&mut self, operation: Operation, completion: Completion, guards: &Guards) -> Transition {
        if self.active != Some(operation) { return Transition::none(); }
        match (self.phase, completion) {
            (Phase::RecoveringSend, Completion::RecoveryChecked) |
            (Phase::ConfirmingSentFolder, Completion::SentFolderConfirmed) => {
                if !self.send_snapshot_ready(guards) {
                    return self.end(Effect::RecoveryUnavailable);
                }
                if self.phase == Phase::RecoveringSend && guards.upload_sent_messages && !guards.has_sent_folder {
                    return self.step(Phase::ConfirmingSentFolder, Effect::ConfirmMissingSentFolder);
                }
                self.step(Phase::PreparingSend, Effect::PrepareSend)
            }
            (Phase::PreparingSend, Completion::PreparationReady) => {
                self.prepared_send = true;
                if !self.send_snapshot_ready(guards) { return self.end(Effect::RetirePreparedSend); }
                self.step(Phase::BuildingSend, Effect::BuildSend)
            }
            (Phase::PreparingSend, Completion::PreparationFailed) => self.end(Effect::RecoveryUnavailable),
            (Phase::BuildingDraft, Completion::BuildSucceeded) => {
                if self.edit != self.operation_edit || !guards.account_available || guards.initializing_draft ||
                    !guards.source_ready || !guards.draft_recipients_ready || !guards.attachments_ready ||
                    guards.missing_draft_parts || !guards.has_drafts_folder {
                    return self.end(Effect::SaveFailed);
                }
                self.step(Phase::SavingDraft, Effect::SaveDraft)
            }
            (Phase::BuildingSend, Completion::BuildSucceeded) => {
                if !self.send_snapshot_ready(guards) { return self.end(Effect::RetirePreparedSend); }
                self.step(Phase::QueueingSend, Effect::QueueSend)
            }
            (Phase::RecoveringSend | Phase::ConfirmingSentFolder | Phase::PreparingSend | Phase::BuildingDraft | Phase::BuildingSend, Completion::BuildCancelled) => {
                let effect = if self.prepared_send { Effect::RetirePreparedSend } else { Effect::None };
                self.end(effect)
            }
            (Phase::BuildingDraft | Phase::BuildingSend, Completion::BuildFailed) => {
                // BuildFailed carries the operation token so the application can
                // retire an already prepared send together with reporting failure.
                self.end(Effect::BuildFailed)
            }
            (Phase::SavingDraft, Completion::SaveSucceeded) => {
                self.saved_edit = self.operation_edit;
                use crate::composer_write::Write;
                match Write::outcome(true, self.is_dirty(), self.progress.close_after_save()) {
                    Write::Close => self.finish(),
                    _ => self.end(Effect::None),
                }
            }
            (Phase::SavingDraft, Completion::SaveFailed) => {
                self.progress.set_close_after_save(false);
                if !self.is_dirty() { self.mark_edited(); }
                self.end(Effect::SaveFailed)
            }
            (Phase::QueueingSend, Completion::QueueAccepted) => { self.saved_edit = self.operation_edit; self.finish() }
            (Phase::QueueingSend, Completion::QueueRejected) => {
                if !self.is_dirty() { self.mark_edited(); }
                self.end(Effect::QueueFailed)
            },
            _ => Transition::none(),
        }
    }
    /// Invalidate callbacks when the account or editor identity changes. The
    /// owner must never call this while a write is in flight; it must reconcile
    /// that write first rather than falsely treating it as cancelled.
    pub fn retire_idle(&mut self) -> bool {
        if self.is_busy() { return false; }
        self.active = None;
        self.phase = Phase::Finished;
        true
    }
    fn send_snapshot_ready(&self, guards: &Guards) -> bool {
        self.edit == self.operation_edit && guards.account_available && !guards.initializing_draft &&
            guards.source_ready && guards.send_recipients_ready && guards.reply_to_ready &&
            guards.attachments_ready && !guards.missing_draft_parts &&
            (!guards.subject_empty || self.progress.subject_warned())
    }
    fn notice(&self, effect: Effect) -> Transition { Transition { operation: None, effect } }
    fn step(&mut self, phase: Phase, effect: Effect) -> Transition {
        self.phase = phase;
        Transition { operation: self.active, effect }
    }
    fn end(&mut self, effect: Effect) -> Transition {
        let result = Transition { operation: self.active.take(), effect };
        self.phase = Phase::Idle;
        self.prepared_send = false;
        result
    }
    fn finish(&mut self) -> Transition {
        let result = self.end(Effect::Finish);
        self.phase = Phase::Finished;
        result
    }
}
