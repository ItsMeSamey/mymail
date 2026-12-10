//! Composer exit decisions. These are application intents, never draft deletion
//! or navigation side effects. Dialog receipts cannot cross accounts or drafts.
use alloc::string::{String, ToString};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DraftDialog { ConfirmDiscard, SaveOrDiscard, DiscardWithoutDraftFolder }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DraftDecision { Save, KeepSavedDraft, Discard, DiscardWithNotice }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DialogTicket(u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DialogRequest { pub ticket: DialogTicket, pub kind: DraftDialog }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Destination { Finish, DefaultFolder }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CloseRequest {
    pub destination: Destination,
    /// The application must revalidate ownership before executing this intent.
    pub delete_draft: Option<i64>,
    pub clear_editor: bool,
    pub discarded_notice: bool,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum NavigationEffect {
    None,
    ShowDecision(DialogRequest),
    Save { navigate_up: bool },
    Close(CloseRequest),
}
pub struct NavigationContext<'a> {
    pub account_id: &'a str,
    pub draft_id: Option<i64>,
    pub edit_draft_mode: bool,
    pub pending_write: bool,
    pub initializing: bool,
    pub retired: bool,
    pub dirty: bool,
    pub nonempty: bool,
    pub has_drafts_folder: bool,
}
struct PendingDialog {
    request: DialogRequest,
    account_id: String,
    draft_id: Option<i64>,
    navigate_up: bool,
}
pub struct Navigation {
    navigate_up: bool,
    next_ticket: u64,
    pending: Option<PendingDialog>,
}
impl Default for Navigation { fn default() -> Self { Self::new() } }
impl Navigation {
    pub fn new() -> Self { Self { navigate_up: false, next_ticket: 0, pending: None } }
    pub fn navigate_up(&self) -> bool { self.navigate_up }
    pub fn cancel_dialog(&mut self) { self.pending = None; }
    /// Retire only the sheet that issued this receipt; a late Back/dismiss event
    /// must not close a newer decision sheet.
    pub fn cancel_ticket(&mut self, ticket: DialogTicket) -> bool {
        if !self.pending.as_ref().is_some_and(|pending| pending.request.ticket == ticket) {
            return false;
        }
        self.pending = None;
        true
    }

    pub fn request_exit(&mut self, navigate_up: bool, ctx: &NavigationContext<'_>) -> NavigationEffect {
        if ctx.retired || ctx.pending_write { return NavigationEffect::None; }
        self.cancel_dialog();
        if ctx.initializing { return Self::finish(); }
        self.navigate_up = navigate_up;
        if ctx.dirty && ctx.nonempty {
            let kind = if ctx.has_drafts_folder { DraftDialog::SaveOrDiscard }
                else { DraftDialog::DiscardWithoutDraftFolder };
            self.ask(kind, ctx)
        } else if ctx.draft_id.is_none() {
            self.discard(ctx, false)
        } else {
            NavigationEffect::Close(CloseRequest {
                destination: if navigate_up && !ctx.edit_draft_mode { Destination::DefaultFolder }
                    else { Destination::Finish },
                delete_draft: None, clear_editor: false, discarded_notice: false,
            })
        }
    }

    pub fn request_discard(&mut self, confirm: bool, ctx: &NavigationContext<'_>) -> NavigationEffect {
        if ctx.retired || ctx.pending_write { return NavigationEffect::None; }
        self.cancel_dialog();
        if ctx.initializing { return Self::finish(); }
        if confirm { self.ask(DraftDialog::ConfirmDiscard, ctx) } else { self.discard(ctx, false) }
    }

    pub fn decide(&mut self, ticket: DialogTicket, decision: DraftDecision,
        ctx: &NavigationContext<'_>) -> NavigationEffect {
        let Some(pending) = self.pending.as_ref() else { return NavigationEffect::None; };
        if pending.request.ticket != ticket { return NavigationEffect::None; }
        if ctx.retired || ctx.initializing || ctx.pending_write ||
            pending.account_id != ctx.account_id || pending.draft_id != ctx.draft_id {
            self.cancel_dialog();
            return NavigationEffect::None;
        }
        // A callback may only activate a choice actually present in its dialog.
        let admitted = match pending.request.kind {
            DraftDialog::ConfirmDiscard => decision == DraftDecision::Discard,
            DraftDialog::SaveOrDiscard => decision == DraftDecision::Save ||
                (pending.draft_id.is_some() && decision == DraftDecision::KeepSavedDraft) ||
                (pending.draft_id.is_none() && decision == DraftDecision::Discard),
            DraftDialog::DiscardWithoutDraftFolder => decision == DraftDecision::DiscardWithNotice,
        };
        if !admitted { return NavigationEffect::None; }
        self.navigate_up = pending.navigate_up;
        self.cancel_dialog();
        match decision {
            DraftDecision::Save => NavigationEffect::Save { navigate_up: self.navigate_up },
            DraftDecision::KeepSavedDraft => self.close_without_changes(None, false),
            DraftDecision::Discard => self.discard(ctx, false),
            DraftDecision::DiscardWithNotice => self.discard(ctx, true),
        }
    }

    fn ask(&mut self, kind: DraftDialog, ctx: &NavigationContext<'_>) -> NavigationEffect {
        self.next_ticket = self.next_ticket.checked_add(1).expect("compose dialog generation exhausted");
        let request = DialogRequest { ticket: DialogTicket(self.next_ticket), kind };
        self.pending = Some(PendingDialog { request, account_id: ctx.account_id.to_string(),
            draft_id: ctx.draft_id, navigate_up: self.navigate_up });
        NavigationEffect::ShowDecision(request)
    }
    fn discard(&self, ctx: &NavigationContext<'_>, notice: bool) -> NavigationEffect {
        self.close_without_changes(ctx.draft_id, notice)
    }
    fn close_without_changes(&self, delete_draft: Option<i64>, discarded_notice: bool) -> NavigationEffect {
        NavigationEffect::Close(CloseRequest { destination: if self.navigate_up { Destination::DefaultFolder }
            else { Destination::Finish }, delete_draft, clear_editor: true, discarded_notice })
    }
    fn finish() -> NavigationEffect {
        NavigationEffect::Close(CloseRequest { destination: Destination::Finish,
            delete_draft: None, clear_editor: false, discarded_notice: false })
    }
}

/// Pause always retires transient input first. This predicate only decides
/// whether the owner should then request an implicit save.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct PauseContext {
    pub changing_configuration: bool,
    pub building_message: bool,
    pub pending_write: bool,
    pub in_subactivity: bool,
}
impl PauseContext {
    pub fn requests_implicit_save(self) -> bool {
        !self.changing_configuration && !self.building_message && !self.pending_write && !self.in_subactivity
    }
}
