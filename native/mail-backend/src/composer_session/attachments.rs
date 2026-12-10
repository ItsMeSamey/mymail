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
        let Some(a) = self.attachments.iter_mut().find(|a| a.token == token && a.stage == AttachmentStage::UriOnly) else { return false; };
        a.metadata = metadata;
        a.stage = AttachmentStage::Metadata;
        self.effects.push(AttachmentEffect::LoadContent(a.clone()));
        true
    }
    pub fn content_loaded(&mut self, token: LoaderToken, file_name: String) -> bool {
        let Some(a) = self.attachments.iter_mut().find(|a| a.token == token && a.stage == AttachmentStage::Metadata) else { return false; };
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
    pub fn cancel_waiting(&mut self) {
        if matches!(self.waiting, WaitingAction::Send | WaitingAction::Save) {
            self.effects.push(AttachmentEffect::DismissWaiting);
        }
        self.waiting = WaitingAction::None;
    }
    pub fn request_action(&mut self, action: WaitingAction) -> Gate {
        if action == WaitingAction::None { return Gate::Blocked; }
        if self.waiting == WaitingAction::ImplicitSave && action != WaitingAction::ImplicitSave {
            self.waiting = WaitingAction::None;
        }
        if self.waiting != WaitingAction::None { return Gate::Deferred; }
        // Implicit saving must never discard an attachment that failed loading.
        if action == WaitingAction::ImplicitSave && (!self.failed_uris.is_empty() || self.download == DownloadState::Failed) {
            return Gate::Blocked;
        }
        if self.download == DownloadState::Failed {
            self.download = DownloadState::InProgress;
            self.effects.push(AttachmentEffect::DownloadCompleteMessage);
        }
        if self.has_loading() || self.download == DownloadState::InProgress {
            self.waiting = action;
            if action != WaitingAction::ImplicitSave { self.effects.push(AttachmentEffect::ShowWaiting(action)); }
            Gate::Deferred
        } else { Gate::Ready }
    }
    /// Call after inserting all currently available draft attachments. A partial
    /// draft is held until the original message is complete; no missing part is dropped.
    pub fn process_draft_parts(&mut self, all_parts_available: bool, message_incomplete: bool) {
        if all_parts_available && !message_incomplete {
            self.download = DownloadState::None;
            self.resume_waiting();
        } else {
            match self.download {
                DownloadState::None => {
                    self.download = DownloadState::InProgress;
                    self.effects.push(AttachmentEffect::DownloadCompleteMessage);
                }
                DownloadState::InProgress if !message_incomplete => self.download_failed(),
                DownloadState::Failed => self.effects.push(AttachmentEffect::MissingPartsWarning),
                _ => (),
            }
        }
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
    pub fn download_failed(&mut self) {
        if self.download != DownloadState::InProgress { return; }
        self.download = DownloadState::Failed;
        self.cancel_waiting();
        self.effects.push(AttachmentEffect::MissingPartsWarning);
    }
    fn resume_waiting(&mut self) {
        if self.suspended || self.waiting == WaitingAction::None || self.has_loading() || self.download != DownloadState::None { return; }
        if self.waiting == WaitingAction::ImplicitSave && !self.failed_uris.is_empty() { self.cancel_waiting(); return; }
        let action = self.waiting;
        self.cancel_waiting();
        self.effects.push(AttachmentEffect::ResumeAction(action));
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
        if !snapshot.includes_inline_state && state.waiting != WaitingAction::None {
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
            match a.stage {
                AttachmentStage::UriOnly => state.effects.push(AttachmentEffect::LoadMetadata(a.clone())),
                AttachmentStage::Metadata => state.effects.push(AttachmentEffect::LoadContent(a.clone())),
                _ => (),
            }
        }
        if state.download == DownloadState::InProgress { state.effects.push(AttachmentEffect::DownloadCompleteMessage); }
        state
    }
}
