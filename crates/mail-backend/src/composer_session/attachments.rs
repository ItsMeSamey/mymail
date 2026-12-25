//! Composer attachment owner, ported from AttachmentPresenter. Effects are requests,
//! never I/O; the host must return the exact loader token with each completion.
use alloc::{collections::BTreeSet, string::String, vec::Vec};
use crate::compose_presentation::{attachment_row, AttachmentRow, AttachmentStage};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LoaderToken(pub u64);
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Metadata {
    pub content_type: Option<String>,
    pub name: Option<String>,
    pub size: Option<i64>,
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Attachment {
    pub uri: String,
    pub token: LoaderToken,
    pub stage: AttachmentStage,
    pub metadata: Metadata,
    pub file_name: Option<String>,
    pub allow_message_type: bool,
    pub internal: bool,
    pub content_id: Option<String>,
}
impl Attachment {
    pub fn row(&self, resolved_mime: Option<&str>) -> Option<AttachmentRow<'_>> {
        attachment_row(self.stage, self.metadata.name.as_deref(), self.metadata.size, resolved_mime)
    }
}
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum WaitingAction { #[default] None, Send, Save, ImplicitSave }
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum DownloadState { #[default] None, InProgress, Failed }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Gate { Ready, Deferred, Blocked }
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum AttachmentEffect {
    LoadMetadata(Attachment),
    LoadContent(Attachment),
    CancelLoader(LoaderToken),
    Changed,
    ShowWaiting(WaitingAction),
    DismissWaiting,
    LoadFailure,
    MissingPartsWarning,
    MissingForwardMessageWarning,
    DownloadCompleteMessage,
    /// Re-enter the composer's checks, not an instruction to perform network I/O.
    ResumeAction(WaitingAction),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CopyPhase { Metadata, Content }

impl CopyPhase {
    pub fn for_stage(stage: AttachmentStage) -> Option<Self> {
        match stage {
            AttachmentStage::UriOnly => Some(Self::Metadata),
            AttachmentStage::Metadata => Some(Self::Content),
            _ => None,
        }
    }

    pub fn delivered(self, current: AttachmentStage, result: AttachmentStage) -> CopyDelivery {
        if Self::for_stage(current) != Some(self) { return CopyDelivery::Ignore; }
        let expected = match self {
            Self::Metadata => AttachmentStage::Metadata,
            Self::Content => AttachmentStage::Complete,
        };
        if result == expected { CopyDelivery::Accept } else { CopyDelivery::Fail }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CopyDelivery { Ignore, Fail, Accept }

/// Old snapshots omitted inline copies. A pending action must not resume from
/// a snapshot that could silently drop those parts.
pub fn restore_blocks_waiting(waiting: WaitingAction, includes_inline: bool) -> bool {
    !includes_inline && waiting != WaitingAction::None
}

// Android reserves low IDs for non-attachment loaders and persists an offset,
// not the LoaderManager ID. The host owns occupancy and publishes the returned
// next offset before touching the platform to preserve the existing order.
const FIRST_ANDROID_ID: i32 = 64;
const MAX_ANDROID_OFFSET: i32 = i32::MAX - FIRST_ANDROID_ID;

pub fn android_slot_is_restorable(id: i32) -> bool {
    id >= FIRST_ANDROID_ID
}

pub fn android_slot_step(offset: i32, first_id: Option<i32>) -> Option<(i32, i32)> {
    let normalized = if (0..=MAX_ANDROID_OFFSET).contains(&offset) { offset } else { 0 };
    let id = FIRST_ANDROID_ID + normalized;
    if first_id == Some(id) { return None; }
    let next = if normalized == MAX_ANDROID_OFFSET { 0 } else { normalized + 1 };
    Some((id, next))
}

/// Value-only projection: Android retains LoaderManager and the saved URI
/// bundles, desktop owns AttachmentSession. Neither needs a second queue.
pub struct Transfer {
    pub waiting: WaitingAction,
    pub download: DownloadState,
    pub loading: bool,
    pub failed: bool,
    pub suspended: bool,
}
pub enum Event {
    Request(WaitingAction), DraftParts { available: bool, incomplete: bool },
    DownloadFailed, Resume, Cancel,
}
impl Transfer {
    fn cancel(&mut self, emit: &mut impl FnMut(AttachmentEffect)) {
        if matches!(self.waiting, WaitingAction::Send | WaitingAction::Save) {
            emit(AttachmentEffect::DismissWaiting);
        }
        self.waiting = WaitingAction::None;
    }

    /// Effects must be queued until both returned state fields have been
    /// published. In particular DownloadCompleteMessage can fail synchronously.
    pub fn apply(&mut self, event: Event, mut emit: impl FnMut(AttachmentEffect)) -> Gate {
        use AttachmentEffect::*;
        use DownloadState::{Failed, InProgress};
        use WaitingAction::ImplicitSave;
        match event {
            Event::Request(action) => {
                if action == WaitingAction::None { return Gate::Blocked; }
                if self.waiting == ImplicitSave && action != ImplicitSave {
                    self.waiting = WaitingAction::None;
                }
                if self.waiting != WaitingAction::None { return Gate::Deferred; }
                if action == ImplicitSave && (self.failed || self.download == Failed) {
                    return Gate::Blocked;
                }
                if self.download == Failed {
                    self.download = InProgress;
                    emit(DownloadCompleteMessage);
                }
                if !self.loading && self.download == DownloadState::None { return Gate::Ready; }
                self.waiting = action;
                if action != ImplicitSave { emit(ShowWaiting(action)); }
                return Gate::Deferred;
            }
            Event::DraftParts { available: true, incomplete: false } => self.download = DownloadState::None,
            Event::DraftParts { incomplete, .. } => {
                match self.download {
                    DownloadState::None => {
                        self.download = InProgress;
                        emit(DownloadCompleteMessage);
                    }
                    InProgress if !incomplete => return self.apply(Event::DownloadFailed, emit),
                    Failed => emit(MissingPartsWarning),
                    _ => (),
                }
                return Gate::Blocked;
            }
            Event::DownloadFailed => {
                if self.download == InProgress {
                    self.download = Failed;
                    self.cancel(&mut emit);
                    emit(MissingPartsWarning);
                }
                return Gate::Blocked;
            }
            Event::Cancel => { self.cancel(&mut emit); return Gate::Blocked; }
            Event::Resume => (),
        }
        if !self.suspended && self.waiting != WaitingAction::None &&
            !self.loading && self.download == DownloadState::None {
            let action = self.waiting;
            self.cancel(&mut emit);
            if action != ImplicitSave || !self.failed { emit(ResumeAction(action)); }
        }
        Gate::Blocked
    }
}

const ANDROID_ACTIONS: [WaitingAction; 4] = [
    WaitingAction::None, WaitingAction::Send, WaitingAction::Save, WaitingAction::ImplicitSave,
];
const ANDROID_DOWNLOADS: [DownloadState; 3] = [
    DownloadState::None, DownloadState::InProgress, DownloadState::Failed,
];

/// Android transfers share the native action/download state with desktop.
/// Only the Android host posts a Handler and drains platform effects.
pub fn android_transfer_step(
    mut state: i32, event: i32, value: i32, loading: bool, failed: bool, available: bool, incomplete: bool,
) -> Option<i32> {
    const WAIT: i32 = 3;
    const DOWNLOAD_STATE: i32 = 12;
    const SAVED: i32 = 2048;
    const POSTED: i32 = 4096;
    const READY: i32 = 16;
    const SHOW: i32 = 32;
    const DISMISS: i32 = 64;
    const WARN: i32 = 128;
    const DOWNLOAD: i32 = 256;
    const POST: i32 = 512;
    const START_HANDLER: i32 = 8192;
    const LOAD_FAILED: i32 = 16384;
    const CONTINUE_SHIFT: i32 = 16;
    if state & !(WAIT | DOWNLOAD_STATE | SAVED | POSTED) != 0 { return None; }
    let waiting = ANDROID_ACTIONS[(state & WAIT) as usize];
    let download = *ANDROID_DOWNLOADS.get(((state & DOWNLOAD_STATE) >> 2) as usize)?;

    let mut effects = 0;
    let arm = |state: &mut i32, effects: &mut i32| {
        if *state & POSTED == 0 && *state & WAIT != 0 {
            *state |= POSTED;
            *effects |= START_HANDLER;
        }
    };
    let input = match event {
        1..=3 => Some(Event::Request(ANDROID_ACTIONS[event as usize])),
        4 => Some(Event::DraftParts { available, incomplete }),
        5 => Some(Event::DownloadFailed),
        6 => Some(Event::Cancel),
        7 => {
            state &= !POSTED;
            Some(Event::Resume)
        }
        8 => { state |= SAVED; None }
        9 => {
            if !(0..=11).contains(&value) { return None; }
            state = (state & !(WAIT | DOWNLOAD_STATE)) | value;
            None
        }
        10 => {
            if restore_blocks_waiting(waiting, value != 0) {
                state &= !WAIT;
                effects |= DISMISS | LOAD_FAILED;
            }
            None
        }
        11 => {
            arm(&mut state, &mut effects);
            if download == DownloadState::InProgress { effects |= DOWNLOAD; }
            None
        }
        12 => {
            if state & SAVED != 0 {
                state &= !SAVED;
                arm(&mut state, &mut effects);
            }
            None
        }
        13 => { arm(&mut state, &mut effects); None }
        14 => { state &= !POSTED; None }
        15 => { state &= !WAIT; None }
        16 => {
            if waiting == WaitingAction::ImplicitSave { arm(&mut state, &mut effects); }
            None
        }
        _ => return None,
    };
    let Some(input) = input else { return Some(state | effects); };
    let draft = matches!(input, Event::DraftParts { .. });
    // A successful draft attachment receipt posts a tick; never reenter the
    // composer while publishing loader callbacks, or while the Bundle is saved.
    let mut transfer = Transfer { waiting, download, loading, failed, suspended: draft || state & SAVED != 0 };
    if transfer.apply(input, |effect| {
        use AttachmentEffect::*;
        effects |= match effect {
            ShowWaiting(_) => SHOW,
            DismissWaiting => DISMISS,
            MissingPartsWarning => WARN,
            DownloadCompleteMessage => DOWNLOAD,
            ResumeAction(action) => (action as i32) << CONTINUE_SHIFT,
            _ => 0,
        };
    }) == Gate::Ready {
        effects |= READY;
    }
    if draft && transfer.download == DownloadState::None && transfer.waiting != WaitingAction::None {
        effects |= POST;
    }
    Some((state & (SAVED | POSTED)) | (transfer.download as i32) << 2 | transfer.waiting as i32 | effects)
}

#[test]
fn android_handler_admission_survives_rotation_and_rejects_replay() {
    const START: i32 = 8192;
    const SAVED: i32 = 2048;
    const POSTED: i32 = 4096;
    let step = |s, e, v, loading, failed| android_transfer_step(s, e, v, loading, failed, false, false).unwrap();
    let pending = step(0, 2, 0, true, false);
    assert_eq!(pending, 2 | 32);
    let state = step(pending & 15, 13, 0, false, false);
    assert_eq!(state, 2 | POSTED | START);
    let armed = state & !START;
    assert_eq!(step(armed, 13, 0, false, false), armed);
    let saved = step(armed, 8, 0, false, false);
    assert_eq!(saved, 2 | SAVED | POSTED);
    let suspended = step(saved, 7, 0, false, false);
    assert_eq!(suspended, 2 | SAVED);
    let resumed = step(suspended, 12, 0, false, false);
    assert_eq!(resumed, 2 | START | POSTED);
    let retried = step(resumed & !START, 14, 0, false, false);
    assert_eq!(retried, 2);
    let armed_again = step(retried, 13, 0, false, false) & !START;
    assert_eq!(step(armed_again, 7, 0, false, false), 64 | (2 << 16));
    assert_eq!(step(0, 7, 0, false, false), 0);
}

#[test]
fn android_restore_drops_an_unsafe_wait_but_does_not_drop_an_active_download() {
    let step = |s,e,v| android_transfer_step(s,e,v,false,false,false,false).unwrap();
    let waiting_on_network = 5;
    let restored = step(0, 9, waiting_on_network);
    assert_eq!(step(restored, 10, 1), restored);
    assert_eq!(step(restored, 11, 0), restored | 4096 | 8192 | 256);
    let blocked = step(restored, 10, 0);
    assert_eq!(blocked, 4 | 64 | 16384);
    assert_eq!(step(blocked & 15, 11, 0), 4 | 256);
    assert_eq!(step(restored, 15, 0), 4);
    assert_eq!(step(restored, 16, 0), restored);
}

#[cfg(test)]
#[test]
fn retry_failure_and_saved_state_cannot_replay_transfers() {
    use AttachmentEffect::*;
    let mut state = Transfer { waiting: WaitingAction::None, download: DownloadState::Failed,
        loading: false, failed: false, suspended: false };
    let mut effects = Vec::new();
    assert_eq!(state.apply(Event::Request(WaitingAction::Send), |e| effects.push(e)), Gate::Deferred);
    assert_eq!(effects, [DownloadCompleteMessage, ShowWaiting(WaitingAction::Send)]);
    effects.clear();
    state.apply(Event::DownloadFailed, |e| effects.push(e));
    state.apply(Event::Resume, |e| effects.push(e));
    assert_eq!(effects, [DismissWaiting, MissingPartsWarning]);
    effects.clear();
    state.download = DownloadState::None;
    state.waiting = WaitingAction::ImplicitSave;
    state.suspended = true;
    state.apply(Event::Resume, |e| effects.push(e));
    assert_eq!(state.waiting, WaitingAction::ImplicitSave);
    state.suspended = false;
    state.failed = true;
    state.apply(Event::Resume, |e| effects.push(e));
    assert!(effects.is_empty());
    assert_eq!(state.waiting, WaitingAction::None);
}

#[derive(Clone, Debug)]
pub struct AttachmentSnapshot {
    pub attachments: Vec<Attachment>,
    pub failed_uris: BTreeSet<String>,
    pub waiting: WaitingAction,
    pub download: DownloadState,
    pub next_token: u64,
    /// False for old saved state that omitted inline copies.
    pub includes_inline_state: bool,
}
#[derive(Default)]
pub struct AttachmentSession {
    attachments: Vec<Attachment>,
    failed_uris: BTreeSet<String>,
    waiting: WaitingAction,
    download: DownloadState,
    next_token: u64,
    suspended: bool,
    effects: Vec<AttachmentEffect>,
}
impl AttachmentSession {
    pub fn new() -> Self { Self { next_token: 1, ..Self::default() } }
    pub fn attachments(&self) -> &[Attachment] { &self.attachments }
    pub fn failed_uris(&self) -> &BTreeSet<String> { &self.failed_uris }
    pub fn waiting(&self) -> WaitingAction { self.waiting }
    pub fn has_missing_draft_parts(&self) -> bool { self.download != DownloadState::None }
    pub fn has_loading(&self) -> bool {
        self.attachments.iter().any(|a| a.stage != AttachmentStage::Complete)
    }
    pub fn take_effects(&mut self) -> Vec<AttachmentEffect> { core::mem::take(&mut self.effects) }
    fn token(&mut self) -> Option<LoaderToken> {
        let next = self.next_token.max(1);
        self.next_token = next.checked_add(1)?;
        Some(LoaderToken(next))
    }
    pub fn add_external(&mut self, uri: String, content_type: Option<String>) -> Option<LoaderToken> {
        self.add(uri, Metadata { content_type, name: None, size: None }, false, false, None, false)
    }
    pub fn add_internal(&mut self, uri: String, metadata: Metadata) -> Option<LoaderToken> {
        self.add(uri, metadata, true, true, None, true)
    }
    pub fn add_inline(&mut self, uri: String, content_id: String, metadata: Metadata) -> Option<LoaderToken> {
        self.add(uri, metadata, true, true, Some(content_id), true)
    }
    /// Forward-as-attachment starts with metadata discovery, allowing message/rfc822.
    pub fn add_raw_message(&mut self, uri: String) -> Option<LoaderToken> {
        self.add(uri, Metadata { content_type: Some(String::from("message/rfc822")), name: None, size: None }, true, true, None, false)
    }
    fn add(&mut self, uri: String, metadata: Metadata, allow_message_type: bool,
        internal: bool, content_id: Option<String>, metadata_ready: bool) -> Option<LoaderToken> {
        if self.attachments.iter().any(|a| a.uri == uri) { return None; }
        let token = self.token()?;
        let attachment = Attachment { uri, token,
            stage: if metadata_ready { AttachmentStage::Metadata } else { AttachmentStage::UriOnly },
            metadata, file_name: None, allow_message_type, internal, content_id };
        if attachment.content_id.is_none() { self.effects.push(AttachmentEffect::Changed); }
        self.effects.push(if metadata_ready { AttachmentEffect::LoadContent(attachment.clone()) }
            else { AttachmentEffect::LoadMetadata(attachment.clone()) });
        self.attachments.push(attachment);
        Some(token)
    }
    pub fn metadata_loaded(&mut self, token: LoaderToken, metadata: Metadata) -> bool {
        let Some(a) = self.attachments.iter_mut().find(|a| a.token == token && CopyPhase::for_stage(a.stage) == Some(CopyPhase::Metadata)) else { return false; };
        a.metadata = metadata;
        a.stage = AttachmentStage::Metadata;
        self.effects.push(AttachmentEffect::LoadContent(a.clone()));
        true
    }
    pub fn content_loaded(&mut self, token: LoaderToken, file_name: String) -> bool {
        let Some(a) = self.attachments.iter_mut().find(|a| a.token == token && CopyPhase::for_stage(a.stage) == Some(CopyPhase::Content)) else { return false; };
        a.file_name = Some(file_name);
        a.stage = AttachmentStage::Complete;
        self.failed_uris.remove(&a.uri);
        self.resume_waiting();
        true
    }
    pub fn load_failed(&mut self, token: LoaderToken) -> bool {
        let Some(index) = self.attachments.iter().position(|a| a.token == token && a.stage != AttachmentStage::Complete) else { return false; };
        let a = self.attachments.remove(index);
        self.failed_uris.insert(a.uri);
        self.cancel_waiting();
        self.effects.push(AttachmentEffect::LoadFailure);
        true
    }
    pub fn remove(&mut self, token: LoaderToken) -> bool {
        let Some(index) = self.attachments.iter().position(|a| a.token == token) else { return false; };
        self.attachments.remove(index);
        self.effects.push(AttachmentEffect::CancelLoader(token));
        self.effects.push(AttachmentEffect::Changed);
        self.resume_waiting();
        true
    }
    fn apply(&mut self, event: Event) -> Gate {
        let mut state = Transfer {
            waiting: self.waiting, download: self.download, suspended: self.suspended,
            loading: self.has_loading(), failed: !self.failed_uris.is_empty(),
        };
        let gate = state.apply(event, |effect| self.effects.push(effect));
        self.waiting = state.waiting;
        self.download = state.download;
        gate
    }
    pub fn cancel_waiting(&mut self) { self.apply(Event::Cancel); }
    pub fn request_action(&mut self, action: WaitingAction) -> Gate {
        self.apply(Event::Request(action))
    }
    /// Call after inserting all currently available draft attachments. A partial
    /// draft is held until the original message is complete; no missing part is dropped.
    pub fn process_draft_parts(&mut self, all_parts_available: bool, message_incomplete: bool) {
        self.apply(Event::DraftParts { available: all_parts_available, incomplete: message_incomplete });
    }
    /// Forwarding regular attachments warns but does not require downloading the
    /// whole source. Forward-as-message cannot attach an incomplete raw message.
    pub fn process_forward_parts(&mut self, all_parts_available: bool) {
        if !all_parts_available { self.effects.push(AttachmentEffect::MissingPartsWarning); }
    }
    pub fn forward_as_attachment(&mut self, raw_uri: String, message_incomplete: bool) -> Option<LoaderToken> {
        if message_incomplete {
            self.effects.push(AttachmentEffect::MissingForwardMessageWarning);
            None
        } else { self.add_raw_message(raw_uri) }
    }
    pub fn download_failed(&mut self) { self.apply(Event::DownloadFailed); }
    fn resume_waiting(&mut self) {
        if self.waiting != WaitingAction::None { self.apply(Event::Resume); }
    }
    pub fn suspend(&mut self) { self.suspended = true; }
    pub fn resume(&mut self) { self.suspended = false; self.resume_waiting(); }
    pub fn snapshot(&self) -> AttachmentSnapshot {
        AttachmentSnapshot { attachments: self.attachments.clone(), failed_uris: self.failed_uris.clone(),
            waiting: self.waiting, download: self.download, next_token: self.next_token, includes_inline_state: true }
    }
    pub fn restore(snapshot: AttachmentSnapshot) -> Self {
        let mut state = Self { attachments: snapshot.attachments, failed_uris: snapshot.failed_uris,
            waiting: snapshot.waiting, download: snapshot.download, next_token: snapshot.next_token.max(1),
            suspended: true, effects: Vec::new() };
        // Never replay a save/send from older incomplete inline state.
        if restore_blocks_waiting(state.waiting, snapshot.includes_inline_state) {
            state.cancel_waiting();
            state.effects.push(AttachmentEffect::LoadFailure);
        }
        // Restore establishes a fresh callback generation, invalidating callbacks
        // retained by the previous owner. Persisted tokens are not capabilities.
        if let Some(maximum) = state.attachments.iter().map(|a| a.token.0).max() {
            state.next_token = state.next_token.max(maximum.saturating_add(1));
        }
        for index in 0..state.attachments.len() {
            let Some(token) = state.token() else {
                state.cancel_waiting();
                state.effects.push(AttachmentEffect::LoadFailure);
                break;
            };
            let a = &mut state.attachments[index];
            a.token = token;
            match CopyPhase::for_stage(a.stage) {
                Some(CopyPhase::Metadata) => state.effects.push(AttachmentEffect::LoadMetadata(a.clone())),
                Some(CopyPhase::Content) => state.effects.push(AttachmentEffect::LoadContent(a.clone())),
                None => (),
            }
        }
        if state.download == DownloadState::InProgress { state.effects.push(AttachmentEffect::DownloadCompleteMessage); }
        state
    }
}

#[cfg(test)]
mod copy_ownership {
    use super::*;

    #[test]
    fn reserved_ids_wrap_without_revisiting_the_first_candidate() {
        assert!(!android_slot_is_restorable(63));
        assert!(android_slot_is_restorable(64));
        assert!(android_slot_is_restorable(i32::MAX));
        assert_eq!(android_slot_step(-1, None), Some((64, 1)));
        assert_eq!(android_slot_step(i32::MAX, None), Some((64, 1)));
        assert_eq!(android_slot_step(MAX_ANDROID_OFFSET, Some(64)), Some((i32::MAX, 0)));
        assert_eq!(android_slot_step(0, Some(64)), None);
    }

    #[test]
    fn only_the_expected_loader_can_complete_its_phase() {
        use AttachmentStage::*;
        assert_eq!(CopyPhase::Metadata.delivered(UriOnly, Metadata), CopyDelivery::Accept);
        assert_eq!(CopyPhase::Metadata.delivered(Metadata, Cancelled), CopyDelivery::Ignore);
        assert_eq!(CopyPhase::Content.delivered(Metadata, Cancelled), CopyDelivery::Fail);
        assert_eq!(CopyPhase::Content.delivered(Metadata, Complete), CopyDelivery::Accept);
        assert_eq!(CopyPhase::Content.delivered(Complete, Complete), CopyDelivery::Ignore);
        assert!(restore_blocks_waiting(WaitingAction::ImplicitSave, false));
        assert!(!restore_blocks_waiting(WaitingAction::Send, true));
    }
}
