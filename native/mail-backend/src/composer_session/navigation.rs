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

/// Resolve Back/Up after the host admits an idle, initialized editor.
/// A clean saved draft is never implicitly deleted.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ExitRoute { Ask(DraftDialog), DiscardNew, Close(Destination) }

pub fn exit_route(
    unsaved_content: bool, has_folder: bool, saved: bool, editing: bool, up: bool,
) -> ExitRoute {
    if unsaved_content {
        ExitRoute::Ask(if has_folder { DraftDialog::SaveOrDiscard }
            else { DraftDialog::DiscardWithoutDraftFolder })
    } else if !saved {
        ExitRoute::DiscardNew
    } else if up && !editing {
        ExitRoute::Close(Destination::DefaultFolder)
    } else {
        ExitRoute::Close(Destination::Finish)
    }
}

impl DraftDialog {
    /// Resolve only actions actually offered on this sheet, including after recreation.
    pub fn decision(self, positive: bool, saved: bool) -> Option<DraftDecision> {
        use DraftDecision::*;
        match (self, positive) {
            (Self::SaveOrDiscard, true) => Some(Save),
            (Self::SaveOrDiscard, false) => Some(if saved { KeepSavedDraft } else { Discard }),
            (Self::ConfirmDiscard, true) => Some(Discard),
            (Self::DiscardWithoutDraftFolder, true) => Some(DiscardWithNotice),
            _ => None,
        }
    }

    /// The same offered actions drive both the host's rendering and the
    /// receipt admission. UI details never authorize a save/delete themselves.
    pub fn panel(self, saved: bool, navigate_up: bool) -> DraftPanel {
        DraftPanel {
            positive: self.decision(true, saved),
            negative: self.decision(false, saved),
            existing_draft_copy: self == Self::SaveOrDiscard && saved,
            top_edge: self == Self::ConfirmDiscard || navigate_up,
            focus_negative: self == Self::SaveOrDiscard,
        }
    }
}

pub struct DraftPanel {
    positive: Option<DraftDecision>,
    negative: Option<DraftDecision>,
    existing_draft_copy: bool,
    top_edge: bool,
    focus_negative: bool,
}

impl DraftPanel {
    pub fn wire(&self) -> i32 {
        let tag = |choice| match choice {
            None => 0,
            Some(DraftDecision::Save) => 1,
            Some(DraftDecision::KeepSavedDraft) => 2,
            Some(DraftDecision::Discard) => 3,
            Some(DraftDecision::DiscardWithNotice) => 4,
        };
        tag(self.positive) | (tag(self.negative) << 3) | (i32::from(self.existing_draft_copy) << 6) |
            (i32::from(self.top_edge) << 7) | (i32::from(self.focus_negative) << 8)
    }

    fn admits(&self, decision: DraftDecision) -> bool {
        self.positive == Some(decision) || self.negative == Some(decision)
    }
}

#[test]
fn a_restored_draft_sheet_offers_only_its_original_explicit_actions() {
    use DraftDialog::*;
    use DraftDecision::*;
    let draft = SaveOrDiscard.panel(true, false);
    assert_eq!(draft.wire(), 1 | (2 << 3) | 64 | 256);
    assert!(draft.admits(Save) && draft.admits(KeepSavedDraft) && !draft.admits(Discard));
    assert_eq!(SaveOrDiscard.panel(false, true).wire(), 1 | (3 << 3) | 128 | 256);
    assert_eq!(ConfirmDiscard.panel(true, false).wire(), 3 | 128);
    assert_eq!(DiscardWithoutDraftFolder.panel(false, false).wire(), 4);
    assert!(!DiscardWithoutDraftFolder.panel(true, true).admits(KeepSavedDraft));
}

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

/// Pending writes own the editor exclusively. Loading an existing draft
/// permits leaving the screen, never mutating or deleting the draft.
#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EditorAccess { Blocked = 0, ExitOnly = 1, Editable = 2 }

pub fn editor_access(pending_write: bool, initializing: bool) -> EditorAccess {
    if pending_write { EditorAccess::Blocked }
    else if initializing { EditorAccess::ExitOnly }
    else { EditorAccess::Editable }
}

impl NavigationContext<'_> {
    fn access(&self) -> EditorAccess {
        if self.retired { EditorAccess::Blocked }
        else { editor_access(self.pending_write, self.initializing) }
    }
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

    fn intercept_exit(&mut self, ctx: &NavigationContext<'_>) -> Option<NavigationEffect> {
        let access = ctx.access();
        if access == EditorAccess::Blocked { return Some(NavigationEffect::None); }
        self.cancel_dialog();
        if access == EditorAccess::ExitOnly { Some(Self::finish()) } else { None }
    }

    pub fn request_exit(&mut self, navigate_up: bool, ctx: &NavigationContext<'_>) -> NavigationEffect {
        if let Some(effect) = self.intercept_exit(ctx) { return effect; }
        self.navigate_up = navigate_up;
        match exit_route(ctx.dirty && ctx.nonempty, ctx.has_drafts_folder, ctx.draft_id.is_some(),
            ctx.edit_draft_mode, navigate_up) {
            ExitRoute::Ask(kind) => self.ask(kind, ctx),
            ExitRoute::DiscardNew => self.discard(ctx, false),
            ExitRoute::Close(destination) => NavigationEffect::Close(CloseRequest {
                destination, delete_draft: None, clear_editor: false, discarded_notice: false,
            }),
        }
    }

    pub fn request_discard(&mut self, confirm: bool, ctx: &NavigationContext<'_>) -> NavigationEffect {
        if let Some(effect) = self.intercept_exit(ctx) { return effect; }
        if confirm { self.ask(DraftDialog::ConfirmDiscard, ctx) } else { self.discard(ctx, false) }
    }

    pub fn decide(&mut self, ticket: DialogTicket, decision: DraftDecision,
        ctx: &NavigationContext<'_>) -> NavigationEffect {
        let Some(pending) = self.pending.as_ref() else { return NavigationEffect::None; };
        if pending.request.ticket != ticket { return NavigationEffect::None; }
        if ctx.access() != EditorAccess::Editable ||
            pending.account_id != ctx.account_id || pending.draft_id != ctx.draft_id {
            self.cancel_dialog();
            return NavigationEffect::None;
        }
        // A callback may only activate a choice actually present in its dialog.
        let panel = pending.request.kind.panel(pending.draft_id.is_some(), pending.navigate_up);
        if !panel.admits(decision) { return NavigationEffect::None; }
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

/// Text and visible attachments suffice on their own. Ask for address
/// evidence only when necessary: some hosts materialize a full token list.
#[repr(i32)]
pub enum ContentCheck { Empty = 0, Present = 1, InspectAddresses = 2 }

impl ContentCheck {
    pub fn probe(dirty: bool, body: bool, subject: bool, attachment: bool) -> Self {
        if !dirty { Self::Empty }
        else if body || subject || attachment { Self::Present }
        else { Self::InspectAddresses }
    }

    pub fn resolve(self, address_evidence: impl FnOnce() -> bool) -> bool {
        match self {
            Self::Empty => false,
            Self::Present => true,
            Self::InspectAddresses => address_evidence(),
        }
    }
}

/// Clearing the final field is still an edit. Autosave must not reuse the
/// nonempty-exit predicate, and must not replace an incomplete stored draft.
pub fn implicit_save_allowed(
    dirty: bool, account: bool, initializing: bool, folder: bool, missing_parts: bool,
) -> bool {
    dirty && account && !initializing && folder && !missing_parts
}

/// A framework action exposes only its own input channels. A URI is not
/// an attachment grant, and AUTOCRYPT data never enables ordinary extras.
pub fn intent_import(tag: i32) -> i32 {
    const DATA: i32 = 1;
    const EXTRAS: i32 = 2;
    const SINGLE: i32 = 4;
    const MULTIPLE: i32 = 8;
    const PEER: i32 = 16;
    const EXTERNAL: i32 = 32;
    match tag {
        1 | 2 => DATA | EXTRAS | EXTERNAL,
        3 => DATA,
        4 => EXTRAS | SINGLE | EXTERNAL,
        5 => EXTRAS | MULTIPLE | EXTERNAL,
        6 => PEER | EXTERNAL,
        _ => 0,
    }
}

#[test]
fn launch_intent_never_borrows_another_actions_payload_channel() {
    assert_eq!((0..=7).map(intent_import).collect::<alloc::vec::Vec<_>>(), [0, 35, 35, 1, 38, 42, 48, 0]);
    assert_eq!(intent_import(-1), 0);
}

/// The upper half belongs to the framework. The four tagged owners return
/// exactly the mask the host must strip: never erase a second tag.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum ActivityOwner {
    Capture = -1,
    Framework = 0,
    Recipients = 1 << 8,
    Source = 1 << 9,
    Attachments = 1 << 10,
    Builder = 1 << 11,
}

pub fn activity_owner(request: i32, camera: i32, success: bool) -> ActivityOwner {
    use ActivityOwner::*;
    if u16::try_from(request).is_err() { return Framework; }
    for owner in [Builder, Recipients, Source, Attachments] {
        if request & owner as i32 != 0 { return owner; }
    }
    if request == camera && success { Capture } else { Framework }
}

/// A cancelled provider interaction still refreshes status. In contrast a
/// contact/file picker needs a successful intent, not necessarily a data URI:
/// attachments can carry ClipData and contacts accept a nullable URI.
pub fn picker_result(request: i32, attachment: bool, usable: bool) -> i32 {
    match (attachment, request) {
        (true, 1) | (false, 1..=3) if usable => request,
        (true, 1) => 0,
        (true, _) => -1,
        (false, 4 | 5) => request,
        _ => 0,
    }
}

#[test]
fn result_owner_preserves_mask_priority_and_foreign_requests() {
    use ActivityOwner::*;
    for code in [i32::MIN, -1, 0x1_0801, 0x4000_0102, 0x1_0006] {
        assert_eq!(activity_owner(code, 6, true), Framework);
    }
    assert_eq!(activity_owner(6, 6, false), Framework);
    assert_eq!(activity_owner(6, 6, true), Capture);
    for request in 0..=0xffff {
        let owner = activity_owner(request, 6, false);
        let expected = if request & 0x800 != 0 { Builder }
            else if request & 0x100 != 0 { Recipients }
            else if request & 0x200 != 0 { Source }
            else if request & 0x400 != 0 { Attachments }
            else { Framework };
        assert_eq!(owner, expected);
        if owner != Framework {
            assert_eq!(request ^ owner as i32, request & !(owner as i32));
        }
    }
}

#[test]
fn picker_cancellation_does_not_hide_provider_or_invalid_attachment_receipts() {
    for request in 1..=3 {
        assert_eq!(picker_result(request, false, false), 0);
        assert_eq!(picker_result(request, false, true), request);
    }
    for usable in [false, true] {
        for request in [4, 5] {
            assert_eq!(picker_result(request, false, usable), request);
        }
        assert_eq!(picker_result(0x201, false, usable), 0);
        assert_eq!(picker_result(0x201, true, usable), -1);
        assert_eq!(picker_result(1, true, usable), i32::from(usable));
    }
}
