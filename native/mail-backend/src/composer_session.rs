//! Portable composer owner. Effects request work; they never perform I/O.
use alloc::{string::String, vec::Vec};
use core::sync::atomic::{AtomicU64, Ordering};
use crate::compose_recipients::{RecipientEntry, RecipientField};
use crate::compose_presentation::{QuoteState, QuoteStyle, SignaturePosition};
pub use crate::composer_attachments as attachments;
pub mod draft_revision;
pub mod identity;
pub mod lifecycle;
pub use crate::composer_navigation as navigation;
pub mod quote;
pub mod recipients;
pub mod reply_recipients;
pub use crate::composer_source as source;
use lifecycle::{Completion, Effect, Guards, Lifecycle, Operation, Phase, Request, Transition};
use source::{ComposeAction, SourceSession};
static NEXT_SESSION: AtomicU64 = AtomicU64::new(1);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SessionId(u64);
#[derive(Clone, Copy)]
pub struct Callback<T> { pub session: SessionId, pub token: T }
#[derive(Clone, Copy, Default)]
pub struct AccountPolicy {
    pub available: bool, pub has_drafts_folder: bool, pub upload_sent_messages: bool,
    pub has_sent_folder: bool, pub crypto_ready: bool, pub reply_to_ready: bool,
}
pub enum SessionEffect {
    Operation(Callback<Transition>), Attachment(Callback<attachments::AttachmentEffect>),
    AccountChanged { previous_account: String, previous_draft: Option<draft_revision::DraftKey> },
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountHandoff {
    pub previous_account: String,
    pub previous_draft: Option<draft_revision::DraftKey>,
}
/// Process-recreation content only. Move the live session instead when retaining
/// asynchronous operations across a configuration change.
pub struct ComposerSnapshot {
    pub subject: String, pub body: String, pub reply_to: String,
    pub request_read_receipt: bool, pub replied_to: Option<String>, pub references: Option<String>,
    pub lifecycle: lifecycle::LifecycleSnapshot,
    pub revision: draft_revision::DraftRevisionSnapshot,
    pub identity: identity::IdentitySnapshot,
    pub recipients: recipients::RecipientSnapshot,
    pub attachments: attachments::AttachmentSnapshot,
    pub quote: quote::QuoteSnapshot,
    pub source: source::SourceSnapshot,
    pub source_closed: bool,
    pub pending_account_handoffs: Vec<AccountHandoff>,
}
pub struct ComposerSession {
    id: SessionId, subject: String, body: String, reply_to: String,
    request_read_receipt: bool, replied_to: Option<String>, references: Option<String>,
    lifecycle: Lifecycle, revision: draft_revision::DraftRevision,
    identity: identity::IdentitySession, recipients: recipients::RecipientState,
    attachments: attachments::AttachmentSession, quote: quote::QuoteSession,
    source: SourceSession, navigation: navigation::Navigation,
    policy: AccountPolicy, effects: Vec<SessionEffect>,
    pending_refresh: Option<(source::SourceTicket, source::SourceDisposition)>,
    pending_account_handoffs: Vec<AccountHandoff>,
}
impl ComposerSession {
    pub fn new(account_id: String, identity: identity::Identity, action: ComposeAction,
        source: Option<source::SourceReference>) -> Self {
        let reply_to = identity.reply_to.clone().unwrap_or_default();
        Self { id: SessionId(NEXT_SESSION.fetch_add(1, Ordering::Relaxed)),
            subject: String::new(), body: String::new(), reply_to, request_read_receipt: false,
            replied_to: None, references: None, lifecycle: Lifecycle::new(),
            revision: draft_revision::DraftRevision::new(None, false),
            identity: identity::IdentitySession::new(account_id, identity, SignaturePosition::BelowQuote),
            recipients: recipients::RecipientState::new(), attachments: attachments::AttachmentSession::new(),
            quote: quote::QuoteSession::new(QuoteState::new(QuoteStyle::Prefix)),
            source: SourceSession::new(action, source), navigation: navigation::Navigation::new(),
            policy: AccountPolicy::default(), effects: Vec::new(), pending_refresh: None,
            pending_account_handoffs: Vec::new() }
    }
    pub fn snapshot(&self) -> ComposerSnapshot {
        ComposerSnapshot {
            subject: self.subject.clone(), body: self.body.clone(), reply_to: self.reply_to.clone(),
            request_read_receipt: self.request_read_receipt, replied_to: self.replied_to.clone(), references: self.references.clone(),
            lifecycle: self.lifecycle.snapshot(), revision: self.revision.snapshot(),
            identity: self.identity.snapshot(), recipients: self.recipients.snapshot(),
            attachments: self.attachments.snapshot(), quote: self.quote.snapshot(), source: self.source.snapshot(),
            source_closed: self.source.closed(), pending_account_handoffs: self.pending_account_handoffs.clone(),
        }
    }
    /// Never replays writes or account handoffs. Reconcile RestoringOperation
    /// against the durable owner and revalidate account policy before new work.
    /// Attachment recovery effects remain queued, with waiting actions suspended
    /// until resume; transient sheets retire.
    pub fn from_snapshot(saved: ComposerSnapshot) -> Self {
        let mut source = SourceSession::new(saved.source.action, None);
        source.restore(saved.source);
        let mut recipients = recipients::RecipientState::restore(saved.recipients);
        if saved.source_closed || saved.lifecycle.phase == Phase::Finished {
            source.close(); recipients.close();
        }
        Self {
            id: SessionId(NEXT_SESSION.fetch_add(1, Ordering::Relaxed)),
            subject: saved.subject, body: saved.body, reply_to: saved.reply_to,
            request_read_receipt: saved.request_read_receipt, replied_to: saved.replied_to, references: saved.references,
            lifecycle: Lifecycle::restore(saved.lifecycle), revision: draft_revision::DraftRevision::restore(saved.revision),
            identity: identity::IdentitySession::from_snapshot(saved.identity), recipients,
            attachments: attachments::AttachmentSession::restore(saved.attachments),
            quote: quote::QuoteSession::from_snapshot(saved.quote), source,
            navigation: navigation::Navigation::new(), policy: AccountPolicy::default(), effects: Vec::new(),
            pending_refresh: None, pending_account_handoffs: saved.pending_account_handoffs,
        }
    }
    pub fn pending_account_handoffs(&self) -> &[AccountHandoff] { &self.pending_account_handoffs }
    /// Acknowledges application-owned reconciliation, never deletes a draft.
    pub fn acknowledge_account_handoff(&mut self, handoff: &AccountHandoff) -> bool {
        let Some(index) = self.pending_account_handoffs.iter().position(|pending| pending == handoff) else { return false; };
        self.pending_account_handoffs.remove(index); true
    }
    pub fn reconcile_restored(&mut self, outcome: lifecycle::RestoredOutcome) -> Transition {
        let result = self.lifecycle.reconcile_restored(outcome);
        self.emit_transition(result); result
    }
    pub fn id(&self) -> SessionId { self.id }
    pub fn callback<T>(&self, token: T) -> Callback<T> { Callback { session: self.id, token } }
    pub fn subject(&self) -> &str { &self.subject }
    pub fn body(&self) -> &str { &self.body }
    pub fn reply_to(&self) -> &str { &self.reply_to }
    pub fn request_read_receipt(&self) -> bool { self.request_read_receipt }
    pub fn replied_to(&self) -> Option<&str> { self.replied_to.as_deref() }
    pub fn references(&self) -> Option<&str> { self.references.as_deref() }
    pub fn recipients(&self) -> &recipients::RecipientState { &self.recipients }
    pub fn attachments(&self) -> &attachments::AttachmentSession { &self.attachments }
    pub fn identity(&self) -> &identity::IdentitySession { &self.identity }
    pub fn quote(&self) -> &quote::QuoteSession { &self.quote }
    pub fn source(&self) -> &SourceSession { &self.source }
    pub fn revision(&self) -> &draft_revision::DraftRevision { &self.revision }
    pub fn phase(&self) -> Phase { self.lifecycle.phase() }
    pub fn active_operation(&self) -> Option<Operation> { self.lifecycle.active_operation() }
    pub fn is_dirty(&self) -> bool { self.lifecycle.is_dirty() }
    pub fn editable(&self) -> bool { !self.lifecycle.is_busy() && self.phase() != Phase::Finished &&
        !self.source.closed() && !self.source.initializing_draft() }
    fn changed(&mut self, changed: bool) -> bool {
        if changed { self.lifecycle.mark_edited(); self.revision.mark_edited(); } changed
    }
    pub fn set_policy(&mut self, policy: AccountPolicy) { self.policy = policy; }
    pub fn edit_subject(&mut self, value: String) -> bool {
        if !self.editable() || self.subject == value { return false; } self.subject = value; self.changed(true)
    }
    pub fn edit_body(&mut self, value: String) -> bool {
        if !self.editable() || self.body == value { return false; } self.body = value; self.changed(true)
    }
    pub fn edit_reply_to(&mut self, value: String) -> bool {
        if !self.editable() || self.reply_to == value { return false; }
        self.reply_to = value; self.policy.reply_to_ready = false; self.changed(true)
    }
    pub fn set_read_receipt(&mut self, value: bool) -> bool {
        if !self.editable() || self.request_read_receipt == value { return false; } self.request_read_receipt = value; true
    }
    pub fn edit_recipient(&mut self, field: RecipientField, text: String) -> bool {
        if !self.editable() { return false; } let changed = self.recipients.set_pending(field, text); self.changed(changed)
    }
    pub fn complete_recipient(&mut self, field: RecipientField, expected: &str, entries: Vec<RecipientEntry>) -> bool {
        if !self.editable() { return false; } let changed = self.recipients.complete(field, expected, entries); self.changed(changed)
    }
    pub fn remove_recipient(&mut self, field: RecipientField, index: usize) -> bool {
        if !self.editable() { return false; } let changed = self.recipients.remove(field, index); self.changed(changed)
    }
    pub fn recipient_focus(&mut self, field: RecipientField) { if self.editable() { self.recipients.focus(field); } }
    pub fn expand_recipients(&mut self) { if self.editable() { self.recipients.expand(); } }
    pub fn leave_recipients(&mut self) { self.recipients.leave(); }
    pub fn edit_signature(&mut self, value: Vec<u16>) -> bool {
        if !self.editable() { return false; } let changed = self.identity.edit_signature(value); self.changed(changed)
    }
    pub fn edit_quote(&mut self, value: Vec<u16>) -> bool {
        if !self.editable() { return false; } let changed = self.quote.edit_plain(value); self.changed(changed)
    }
    pub fn show_quote(&mut self, visible: bool) -> bool {
        if !self.editable() { return false; } let changed = self.quote.set_visible(visible); self.changed(changed)
    }
    pub fn choose_identity(&mut self, target: &identity::SenderSelection,
        accounts: &[identity::AccountIdentities], defaults: Vec<RecipientEntry>, window_focused: bool)
        -> Result<bool, identity::SelectionError> {
        let gate = identity::SelectionGate { pending_write: self.lifecycle.is_busy(),
            initializing_draft: self.source.initializing_draft(), finishing: self.phase() == Phase::Finished,
            destroyed: self.source.closed(), window_focused };
        let Some(change) = self.identity.choose(target, accounts, gate)? else { return Ok(false); };
        if self.reply_to == change.previous_reply_to.unwrap_or_default() {
            self.reply_to = change.reply_to.unwrap_or_default(); self.policy.reply_to_ready = false;
        }
        if change.account_changed {
            self.pending_account_handoffs.push(AccountHandoff {
                previous_account: change.previous_account_id.clone(), previous_draft: self.revision.key(),
            });
            self.effects.push(SessionEffect::AccountChanged { previous_account: change.previous_account_id, previous_draft: self.revision.key() });
            self.revision = draft_revision::DraftRevision::new(None, self.request_read_receipt);
            self.recipients.switch_account(defaults); self.policy = AccountPolicy::default(); self.navigation.cancel_dialog();
        }
        if change.reveal_cc_bcc { self.recipients.expand(); } Ok(self.changed(true))
    }
    pub fn configure_defaults(&mut self, defaults: Vec<RecipientEntry>) {
        self.recipients.configure_defaults(defaults); self.recipients.start_defaults();
    }
    fn guards(&self) -> Guards {
        Guards { account_available: self.policy.available, initializing_draft: self.source.initializing_draft(),
            source_ready: !self.source.blocks_action(), subject_empty: self.subject.is_empty(),
            reply_to_ready: self.reply_to.is_empty() || self.policy.reply_to_ready,
            send_recipients_ready: self.policy.crypto_ready && self.recipients.validate_send().is_ok(),
            draft_recipients_ready: self.recipients.validate_draft(matches!(self.source.action(), ComposeAction::Reply | ComposeAction::ReplyAll)).is_ok(),
            attachments_ready: !self.attachments.has_loading(), missing_draft_parts: self.attachments.has_missing_draft_parts(),
            has_drafts_folder: self.policy.has_drafts_folder, upload_sent_messages: self.policy.upload_sent_messages,
            has_sent_folder: self.policy.has_sent_folder }
    }
    fn emit_transition(&mut self, transition: Transition) {
        if transition.effect != Effect::None { self.effects.push(SessionEffect::Operation(self.callback(transition))); }
    }
    pub fn request(&mut self, request: Request) -> Transition {
        if request == Request::ImplicitSave && !self.attachments.failed_uris().is_empty() {
            return Transition { operation: None, effect: Effect::None };
        }
        let guards = self.guards();
        let result = self.lifecycle.request(request, &guards);
        if let Effect::AttachmentsPending(request) = result.effect {
            self.attachments.request_action(match request { Request::Send => attachments::WaitingAction::Send,
                Request::ExplicitSave => attachments::WaitingAction::Save, Request::ImplicitSave => attachments::WaitingAction::ImplicitSave });
        } else if request == Request::ImplicitSave && self.is_dirty() && guards.account_available &&
            !guards.initializing_draft && guards.source_ready && guards.has_drafts_folder && guards.draft_recipients_ready &&
            !guards.attachments_ready && !guards.missing_draft_parts && !self.lifecycle.is_busy() {
            self.attachments.request_action(attachments::WaitingAction::ImplicitSave);
        }
        self.emit_transition(result); self.collect_attachment_effects(); result
    }
    pub fn complete_operation(&mut self, receipt: Callback<Operation>, completion: Completion) -> Transition {
        if receipt.session != self.id { return Transition { operation: None, effect: Effect::None }; }
        let guards = self.guards(); let result = self.lifecycle.completion(receipt.token, completion, &guards);
        self.emit_transition(result); result
    }
    pub fn take_effects(&mut self) -> Vec<SessionEffect> { core::mem::take(&mut self.effects) }
    fn collect_attachment_effects(&mut self) {
        for effect in self.attachments.take_effects() {
            match effect {
                attachments::AttachmentEffect::Changed => { self.changed(true); }
                attachments::AttachmentEffect::ResumeAction(action) => {
                    let request = match action { attachments::WaitingAction::Send => Some(Request::Send),
                        attachments::WaitingAction::Save => Some(Request::ExplicitSave),
                        attachments::WaitingAction::ImplicitSave => Some(Request::ImplicitSave), _ => None };
                    if let Some(request) = request { self.request(request); }
                }
                effect => self.effects.push(SessionEffect::Attachment(self.callback(effect))),
            }
        }
    }
    pub fn add_attachment(&mut self, uri: String, mime: Option<String>) -> Option<Callback<attachments::LoaderToken>> {
        if !self.editable() { return None; }
        let token = self.attachments.add_external(uri, mime); self.collect_attachment_effects(); token.map(|token| self.callback(token))
    }
    pub fn remove_attachment(&mut self, token: attachments::LoaderToken) -> bool {
        if !self.editable() { return false; }
        let changed = self.attachments.remove(token); self.collect_attachment_effects(); changed
    }
    pub fn attachment_metadata(&mut self, receipt: Callback<attachments::LoaderToken>, metadata: attachments::Metadata) -> bool {
        if receipt.session != self.id || self.phase() == Phase::Finished { return false; }
        let accepted = self.attachments.metadata_loaded(receipt.token, metadata); self.collect_attachment_effects(); accepted
    }
    pub fn attachment_content(&mut self, receipt: Callback<attachments::LoaderToken>, result: Result<String, ()>) -> bool {
        if receipt.session != self.id || self.phase() == Phase::Finished { return false; }
        let accepted = match result { Ok(file) => self.attachments.content_loaded(receipt.token, file), Err(()) => self.attachments.load_failed(receipt.token) };
        self.collect_attachment_effects(); accepted
    }
    pub fn begin_source_load(&mut self) -> Option<Callback<source::SourceLoad>> {
        if self.lifecycle.is_busy() || self.phase() == Phase::Finished { return None; }
        self.pending_refresh = None;
        self.source.begin_load().map(|load| self.callback(load))
    }
    pub fn receive_source(&mut self, receipt: Callback<source::SourceTicket>, readiness: Result<source::SourceReadiness, source::SourceError>) -> source::SourceDisposition {
        if receipt.session != self.id || self.lifecycle.is_busy() || self.phase() == Phase::Finished { return source::SourceDisposition::Ignore; }
        let result = self.source.receive(receipt.token, readiness);
        if matches!(result, source::SourceDisposition::RefreshDraftAttachments | source::SourceDisposition::RefreshQuote) { self.pending_refresh = Some((receipt.token, result)); }
        result
    }
    pub fn continue_without_source(&mut self) -> bool {
        if !self.editable() || !self.source.continue_without_source() { return false; }
        self.recipients.continue_as_new(); self.replied_to = None; self.references = None;
        self.quote.restore(QuoteState::new(QuoteStyle::Prefix)); self.quote.set_source_available(false);
        self.attachments.cancel_waiting();
        let tokens: Vec<_> = self.attachments.attachments().iter().filter(|a| a.internal).map(|a| a.token).collect();
        for token in tokens { self.attachments.remove(token); }
        self.collect_attachment_effects(); self.changed(true)
    }
    pub fn request_plain_quote(&mut self) -> Result<Option<Callback<quote::QuoteTicket>>, quote::QuoteError> {
        if !self.editable() { return Ok(None); }
        let ticket = self.quote.request_plain_edit()?; Ok(ticket.map(|ticket| self.callback(ticket)))
    }
    pub fn complete_quote(&mut self, receipt: Callback<quote::QuoteTicket>, result: Result<quote::GeneratedQuote, quote::QuoteError>) -> bool {
        if receipt.session != self.id || self.lifecycle.is_busy() || self.phase() == Phase::Finished { return false; }
        self.quote.complete(receipt.token, result)
    }
    pub fn pause(&mut self, changing_configuration: bool, in_subactivity: bool) {
        self.attachments.suspend();
        if !changing_configuration && !in_subactivity { self.request(Request::ImplicitSave); }
    }
    pub fn resume(&mut self) { self.attachments.resume(); self.collect_attachment_effects(); }
    fn navigation_context(&self) -> navigation::NavigationContext<'_> {
        navigation::NavigationContext { account_id: &self.identity.current().account_id,
            draft_id: self.revision.key().map(|key| key.id.0), edit_draft_mode: self.source.action() == ComposeAction::EditDraft,
            pending_write: self.lifecycle.is_busy(), initializing: self.source.initializing_draft(),
            retired: self.phase() == Phase::Finished || self.source.closed(), dirty: self.is_dirty(),
            nonempty: navigation::ContentCheck::probe(
                self.is_dirty(), !self.body.is_empty(), !self.subject.is_empty(),
                self.attachments.attachments().iter().any(|a| a.content_id.is_none()),
            ).resolve(|| {
                self.reply_to != self.identity.current().identity.reply_to.clone().unwrap_or_default() ||
                    [RecipientField::To, RecipientField::Cc, RecipientField::Bcc].iter()
                        .any(|&f| self.recipients.editor().field(f).has_content())
            }),
            has_drafts_folder: self.policy.has_drafts_folder }
    }
    pub fn request_exit(&mut self, navigate_up: bool) -> navigation::NavigationEffect {
        let mut navigation = core::mem::take(&mut self.navigation);
        let result = navigation.request_exit(navigate_up, &self.navigation_context()); self.navigation = navigation; result
    }
    pub fn request_discard(&mut self, confirm: bool) -> navigation::NavigationEffect {
        let mut navigation = core::mem::take(&mut self.navigation);
        let result = navigation.request_discard(confirm, &self.navigation_context()); self.navigation = navigation; result
    }
    pub fn decide_exit(&mut self, ticket: navigation::DialogTicket, decision: navigation::DraftDecision) -> navigation::NavigationEffect {
        let mut navigation = core::mem::take(&mut self.navigation);
        let result = navigation.decide(ticket, decision, &self.navigation_context()); self.navigation = navigation; result
    }
    pub fn cancel_exit_dialog(&mut self, ticket: navigation::DialogTicket) -> bool { self.navigation.cancel_ticket(ticket) }
    pub fn close(&mut self) -> bool {
        if !self.lifecycle.retire_idle() { return false; }
        self.source.close(); self.recipients.close(); self.navigation.cancel_dialog(); self.attachments.cancel_waiting(); true
    }
    /// Derive reply destinations and source identity from decoded original headers.
    pub fn apply_message_source(&mut self, receipt: Callback<source::SourceTicket>,
        mut content: SourceContent, recipients: &reply_recipients::ReplyMessageRecipients,
        headers: &identity::SourceIdentityHeaders, accounts: &[identity::AccountIdentities]) -> bool {
        let Some(account) = accounts.iter().find(|account| account.account_id == self.identity.current().account_id) else { return false; };
        let action = self.source.action();
        let draft_fallback = if action == ComposeAction::EditDraft && content.draft_identity.is_none() {
            identity::source_sender_identity(&account.identities, headers).cloned()
        } else { None };
        if matches!(action, ComposeAction::Reply | ComposeAction::ReplyAll) {
            let addresses: Vec<String> = account.identities.iter().filter_map(|identity| identity.email.clone()).collect();
            let derived = reply_recipients::derive(recipients, &addresses, action == ComposeAction::ReplyAll);
            content.to = derived.to; content.cc = derived.cc;
        }
        if !self.apply_source(receipt, content) { return false; }
        if let Some(fallback) = draft_fallback { self.identity.restore_draft(identity::DraftIdentityMetadata::default(), &fallback); }
        if matches!(action, ComposeAction::Reply | ComposeAction::ReplyAll | ComposeAction::Forward | ComposeAction::ForwardAsAttachment) {
            if let Ok(Some(change)) = self.identity.apply_source_identity(accounts, headers) {
                if self.reply_to == change.previous_reply_to.unwrap_or_default() {
                    self.reply_to = change.reply_to.unwrap_or_default(); self.policy.reply_to_ready = false;
                }
            }
        }
        true
    }
    /// Initial source projection is admitted only after a matching successful
    /// decode receipt. Payload extraction remains the MIME/source owner's job.
    pub fn apply_source(&mut self, receipt: Callback<source::SourceTicket>, content: SourceContent) -> bool {
        if receipt.session != self.id || self.lifecycle.is_busy() || self.phase() == Phase::Finished || !self.source.acknowledge_initialization(receipt.token, true) { return false; }
        let keep_dirty = self.is_dirty();
        match self.source.action() {
            ComposeAction::Reply | ComposeAction::ReplyAll | ComposeAction::Forward | ComposeAction::ForwardAsAttachment => {
                let reply = matches!(self.source.action(), ComposeAction::Reply | ComposeAction::ReplyAll);
                let plan = source::SourceHeaders::new(reply, self.subject.is_empty(), content.subject.is_some(),
                    content.message_id.as_ref().is_some_and(|id| !id.is_empty()));
                if plan.seed_subject {
                    self.subject = if reply { crate::draft::reply_subject(content.subject.unwrap_or_default()) }
                        else { crate::draft::forward_subject(content.subject.as_deref()) };
                }
                if reply {
                    self.recipients.initialize_reply(content.to, content.cc, self.source.action() == ComposeAction::ReplyAll);
                }
                if let Some(id) = content.message_id.filter(|_| plan.parent) {
                    self.references = Some(if plan.chain && !content.references.is_empty() {
                        let mut chain = String::with_capacity(content.references.iter().map(String::len).sum::<usize>() + 1 + id.len());
                        for field in content.references { chain.push_str(&field); }
                        chain.push(' '); chain.push_str(&id); chain
                    } else { id.clone() });
                    self.replied_to = Some(id);
                }
            }
            ComposeAction::EditDraft => {
                self.subject = content.subject.unwrap_or_default(); self.body = content.body;
                self.recipients = recipients::RecipientState::new();
                self.recipients.add(RecipientField::To, content.to);
                self.recipients.add(RecipientField::Cc, content.cc);
                self.recipients.add(RecipientField::Bcc, content.bcc);
                self.reply_to = content.reply_to; self.replied_to = content.message_id;
                self.references = content.references.into_iter().next();
                self.request_read_receipt = content.request_read_receipt;
                self.revision = draft_revision::DraftRevision::new(content.draft_key, self.request_read_receipt);
                let fallback = self.identity.current().identity.clone();
                self.identity.restore_draft(content.draft_identity.unwrap_or_default(), &fallback);
            }
            ComposeAction::Compose => return false,
        }
        if let Some(quote) = content.quote { self.quote.restore(quote); }
        self.quote.set_source_available(true);
        for part in content.attachments {
            if let Some(cid) = part.content_id { self.attachments.add_inline(part.uri, cid, part.metadata); }
            else { self.attachments.add_internal(part.uri, part.metadata); }
        }
        // Initial source additions are a baseline, not user edits. Loader intents
        // remain visible, but initial attachment Changed events are suppressed.
        for effect in self.attachments.take_effects() {
            if effect != attachments::AttachmentEffect::Changed {
                self.effects.push(SessionEffect::Attachment(self.callback(effect)));
            }
        }
        if !keep_dirty { self.lifecycle.mark_loaded(); }
        true
    }
    pub fn refresh_draft_attachments(&mut self, receipt: Callback<source::SourceTicket>, parts: Vec<SourceAttachment>, all_available: bool, incomplete: bool) -> bool {
        if receipt.session != self.id || self.lifecycle.is_busy() || self.phase() == Phase::Finished ||
            self.pending_refresh != Some((receipt.token, source::SourceDisposition::RefreshDraftAttachments)) { return false; }
        self.pending_refresh = None;
        for part in parts {
            if let Some(cid) = part.content_id { self.attachments.add_inline(part.uri, cid, part.metadata); }
            else { self.attachments.add_internal(part.uri, part.metadata); }
        }
        self.attachments.process_draft_parts(all_available, incomplete);
        self.collect_attachment_effects(); true
    }
    pub fn refresh_source_quote(&mut self, receipt: Callback<source::SourceTicket>, state: QuoteState) -> bool {
        if receipt.session != self.id || self.lifecycle.is_busy() || self.phase() == Phase::Finished ||
            self.pending_refresh != Some((receipt.token, source::SourceDisposition::RefreshQuote)) { return false; }
        self.pending_refresh = None; self.quote.restore(state); self.quote.set_source_available(true); true
    }
    pub fn save_ticket(&self) -> Callback<draft_revision::SaveTicket> {
        self.callback(self.revision.save_ticket(self.request_read_receipt))
    }
    pub fn acknowledge_draft(&mut self, receipt: Callback<draft_revision::SaveTicket>, key: draft_revision::DraftKey) -> bool {
        receipt.session == self.id && self.revision.acknowledge_saved(receipt.token, key)
    }
}
/// Already decoded MIME/source facts. No provider handles are stored here.
pub struct SourceAttachment {
    pub uri: String, pub metadata: attachments::Metadata, pub content_id: Option<String>,
}
pub struct SourceContent {
    pub subject: Option<String>, pub body: String, pub reply_to: String,
    pub to: Vec<RecipientEntry>, pub cc: Vec<RecipientEntry>, pub bcc: Vec<RecipientEntry>,
    /// Source Message-ID for replies/forwards; the draft's In-Reply-To header
    /// when action is EditDraft (never the draft message's own Message-ID).
    pub message_id: Option<String>,
    /// Original References field values (not tokenized IDs). Reply reproduces
    /// TextUtils.join("", fields); EditDraft retains the first field value.
    pub references: Vec<String>,
    pub quote: Option<QuoteState>, pub attachments: Vec<SourceAttachment>,
    pub draft_key: Option<draft_revision::DraftKey>, pub request_read_receipt: bool,
    pub draft_identity: Option<identity::DraftIdentityMetadata>,
}
