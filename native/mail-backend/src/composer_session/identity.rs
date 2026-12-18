//! Sender ownership and live-choice revalidation. No account or draft I/O.
//! Mirrors MessageCompose.switchToIdentity/processDraftMessage and the native
//! identity dropdown. Draft-header snapshots are not silently replaced by a
//! superficially matching live identity.
use alloc::{string::String, vec::Vec};
use crate::compose_envelope::{draft_sender_option, sender_address_label, SenderAddress};
use crate::compose_presentation::{SignaturePosition, SignatureState};

#[derive(Clone, Default, PartialEq, Eq, PartialOrd, Ord)]
pub struct Identity {
    pub description: Option<String>,
    pub name: Option<String>,
    pub email: Option<String>,
    pub signature: Option<String>,
    pub signature_use: bool,
    pub signature_is_html: bool,
    pub reply_to: Option<String>,
}

#[derive(Clone, PartialEq, Eq)]
pub struct SenderSelection {
    pub account_id: String,
    pub identity: Identity,
    pub draft_snapshot: bool,
}

pub struct AccountIdentities {
    pub account_id: String,
    pub identities: Vec<Identity>,
    pub always_show_cc_bcc: bool,
}

#[derive(Clone, Copy, Default)]
pub struct SelectionGate {
    pub pending_write: bool,
    pub initializing_draft: bool,
    pub finishing: bool,
    pub destroyed: bool,
    pub window_focused: bool,
}
impl SelectionGate {
    pub fn allows_selection(self) -> bool {
        !self.pending_write && !self.initializing_draft && !self.finishing
            && !self.destroyed && self.window_focused
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum SelectionError { Unavailable, CurrentAccountMissing, TargetMissing }

/// Returned only after a validated selection has been committed. The composer
/// uses this to update recipient defaults, quote policy and draft ownership.
pub struct IdentityChange {
    pub previous_account_id: String,
    pub account_changed: bool,
    pub reveal_cc_bcc: bool,
    pub previous_reply_to: Option<String>,
    pub reply_to: Option<String>,
}

/// Presence matters: an empty value in a draft header overrides the account.
#[derive(Default)]
pub struct DraftIdentityMetadata {
    pub name: Option<String>,
    pub email: Option<String>,
    pub signature: Option<String>,
    pub signature_is_html: bool,
    pub local_folder_signature_use: Option<bool>,
}

pub struct IdentitySession {
    current: SenderSelection,
    identity_changed: bool,
    signature_changed: bool,
    signature: SignatureState,
    signature_position: SignaturePosition,
    signature_enabled: bool,
    signature_html_preview: bool,
}

/// Process-recreation state, including the edited signature rather than only
/// the account's original signature. No async operation or dropdown is retained.
#[derive(Clone)]
pub struct IdentitySnapshot {
    pub current: SenderSelection,
    pub identity_changed: bool,
    pub signature_changed: bool,
    pub signature_position: SignaturePosition,
    pub signature_enabled: bool,
    pub signature_html_preview: bool,
    pub signature_crlf: Vec<u16>,
}
impl IdentitySession {
    pub fn new(account_id: String, identity: Identity, position: SignaturePosition) -> Self {
        let mut state = Self {
            current: SenderSelection { account_id, identity, draft_snapshot: false },
            identity_changed: false,
            signature_changed: false,
            signature: SignatureState::new(position),
            signature_position: position,
            signature_enabled: false,
            signature_html_preview: false,
        };
        state.update_signature();
        state
    }
    pub fn current(&self) -> &SenderSelection { &self.current }
    pub fn identity_changed(&self) -> bool { self.identity_changed }
    pub fn signature_changed(&self) -> bool { self.signature_changed }
    pub fn signature(&self) -> &SignatureState { &self.signature }
    pub fn snapshot(&self) -> IdentitySnapshot {
        IdentitySnapshot {
            current: self.current.clone(),
            identity_changed: self.identity_changed,
            signature_changed: self.signature_changed,
            signature_position: self.signature_position,
            signature_enabled: self.signature_enabled,
            signature_html_preview: self.signature_html_preview,
            signature_crlf: self.signature.editable_value_crlf().into_owned(),
        }
    }
    pub fn from_snapshot(saved: IdentitySnapshot) -> Self {
        let mut signature = SignatureState::new(saved.signature_position);
        // Populate hidden signatures as well; disabling must not erase the
        // edited value retained by the original editor hierarchy.
        signature.update(true, saved.signature_html_preview, Some(saved.signature_crlf));
        if !saved.signature_enabled { signature.update(false, false, None); }
        Self {
            current: saved.current,
            identity_changed: saved.identity_changed,
            signature_changed: saved.signature_changed,
            signature,
            signature_position: saved.signature_position,
            signature_enabled: saved.signature_enabled,
            signature_html_preview: saved.signature_html_preview,
        }
    }
    pub fn edit_signature(&mut self, value: Vec<u16>) -> bool {
        let changed = self.signature.edit(value);
        self.signature_changed |= changed;
        changed
    }
    fn update_signature(&mut self) {
        let identity = &self.current.identity;
        self.signature_enabled = identity.signature_use;
        if identity.signature_use {
            self.signature_html_preview = identity.signature_is_html && identity.signature.is_some();
            self.signature.update(true, identity.signature_is_html,
                identity.signature.as_ref().map(|value| value.encode_utf16().collect()));
        } else {
            self.signature.update(false, false, None);
        }
    }

    pub fn choices(&self, accounts: &[AccountIdentities]) -> Vec<SenderSelection> {
        if !accounts.iter().any(|account| account.account_id == self.current.account_id) {
            return Vec::new();
        }
        let mut choices = Vec::new();
        let mut seen = alloc::collections::BTreeSet::new();
        for account in accounts {
            for identity in &account.identities {
                if sender_address_label(identity.email.as_deref()).is_none()
                    || !seen.insert((&account.account_id, identity)) { continue; }
                choices.push(SenderSelection {
                    account_id: account.account_id.clone(), identity: identity.clone(), draft_snapshot: false,
                });
            }
        }
        choices
    }

    /// Index into the supplied current choice list, or None for the retained
    /// snapshot/static sender. Never use this display match to commit a choice.
    pub fn selected_option(&self, choices: &[SenderSelection]) -> Option<usize> {
        if !self.current.draft_snapshot {
            return choices.iter().position(|choice| choice == &self.current);
        }
        draft_sender_option(sender_address(&self.current), choices.iter().map(sender_address))
    }

    pub fn choose(&mut self, target: &SenderSelection, accounts: &[AccountIdentities], gate: SelectionGate)
        -> Result<Option<IdentityChange>, SelectionError>
    {
        if !gate.allows_selection() { return Err(SelectionError::Unavailable); }
        if target == &self.current { return Ok(None); }
        if !accounts.iter().any(|account| account.account_id == self.current.account_id) {
            return Err(SelectionError::CurrentAccountMissing);
        }
        let account = accounts.iter().find(|account| account.account_id == target.account_id)
            .ok_or(SelectionError::TargetMissing)?;
        let identity = account.identities.iter().find(|identity| **identity == target.identity)
            .ok_or(SelectionError::TargetMissing)?;
        if sender_address_label(identity.email.as_deref()).is_none() || target.draft_snapshot {
            return Err(SelectionError::TargetMissing);
        }
        let change = IdentityChange {
            previous_account_id: self.current.account_id.clone(),
            account_changed: self.current.account_id != account.account_id,
            reveal_cc_bcc: self.current.account_id != account.account_id && account.always_show_cc_bcc,
            previous_reply_to: self.current.identity.reply_to.clone(), reply_to: identity.reply_to.clone(),
        };
        self.current = SenderSelection {
            account_id: account.account_id.clone(), identity: identity.clone(), draft_snapshot: false,
        };
        self.identity_changed = true;
        self.update_signature();
        Ok(Some(change))
    }

    /// Restore the sender represented by the draft header, using the already
    /// resolved sender/default identity as fallback. The resulting snapshot has
    /// no account-only description or Reply-To; draft Reply-To loads separately.
    pub fn restore_draft(&mut self, metadata: DraftIdentityMetadata, fallback: &Identity) {
        let plan = crate::compose_envelope::sender_presentation(
            metadata.name.is_some(), metadata.email.is_some(),
            metadata.signature.as_ref().map(|_| metadata.signature_is_html),
            metadata.local_folder_signature_use.unwrap_or(false), fallback.signature_is_html, fallback.signature.is_some(),
        );
        self.signature_changed |= plan.signature_changed;
        self.identity_changed |= plan.changed;
        self.current.identity = Identity {
            name: metadata.name.or_else(|| fallback.name.clone()),
            email: metadata.email.or_else(|| fallback.email.clone()),
            signature: metadata.signature.or_else(|| fallback.signature.clone()),
            signature_use: plan.enabled,
            signature_is_html: plan.html,
            description: None, reply_to: None,
        };
        self.current.draft_snapshot = true;
        self.update_signature();
    }
}

fn sender_address(choice: &SenderSelection) -> SenderAddress<'_, &str> {
    SenderAddress {
        account_id: choice.account_id.as_str(), email: choice.identity.email.as_deref(),
        name: choice.identity.name.as_deref(),
    }
}

/// Original source headers, not the generated reply's To/Cc recipients.
/// Ordering within each header is preserved by the MIME owner.
#[derive(Clone, Default)]
pub struct SourceIdentityHeaders {
    pub from: Vec<crate::compose_recipients::RecipientEntry>,
    pub to: Vec<crate::compose_recipients::RecipientEntry>,
    pub cc: Vec<crate::compose_recipients::RecipientEntry>,
    pub x_original_to: Vec<crate::compose_recipients::RecipientEntry>,
    pub delivered_to: Vec<crate::compose_recipients::RecipientEntry>,
    pub x_envelope_to: Vec<crate::compose_recipients::RecipientEntry>,
}

/// Prefer matching personal name and mailbox; only then fall back to mailbox.
/// Preserve account order when identities share an address.
pub fn find_identity<'a>(identities: &'a [Identity], address: &crate::compose_recipients::RecipientEntry)
    -> Option<&'a Identity>
{
    let matches_email = |identity: &&Identity| optional_ignore_case(identity.email.as_deref(), Some(&address.address));
    identities.iter().filter(matches_email)
        .find(|identity| optional_ignore_case(identity.name.as_deref(), address.name.as_deref()))
        .or_else(|| identities.iter().find(matches_email))
}

pub fn source_recipient_identity<'a>(identities: &'a [Identity], source: &SourceIdentityHeaders)
    -> Option<&'a Identity>
{
    [&source.to, &source.cc, &source.x_original_to, &source.delivered_to, &source.x_envelope_to]
        .into_iter().flat_map(|addresses| addresses.iter())
        .find_map(|address| find_identity(identities, address))
        .or_else(|| identities.first())
}

/// Drafts without identity metadata use the first matching From sender and
/// otherwise retain the existing fallback identity.
pub fn source_sender_identity<'a>(identities: &'a [Identity], source: &SourceIdentityHeaders)
    -> Option<&'a Identity>
{
    source.from.iter().find_map(|address| find_identity(identities, address))
}

impl IdentitySession {
    /// Reply/forward source loading uses the owning account only. Unlike user
    /// selection this is initialization, so it is not gated on window focus.
    /// Source loading must already have passed the composer's receipt guard.
    /// The legacy owner deliberately does not switch when the match is the
    /// account default, even if the current sender is a different identity.
    pub fn apply_source_identity(&mut self, accounts: &[AccountIdentities], source: &SourceIdentityHeaders)
        -> Result<Option<IdentityChange>, SelectionError>
    {
        let account = accounts.iter().find(|account| account.account_id == self.current.account_id)
            .ok_or(SelectionError::CurrentAccountMissing)?;
        let Some(identity) = source_recipient_identity(&account.identities, source) else { return Ok(None); };
        if account.identities.first().is_some_and(|default| core::ptr::eq(default, identity)) {
            return Ok(None);
        }
        let change = IdentityChange {
            previous_account_id: self.current.account_id.clone(), account_changed: false, reveal_cc_bcc: false,
            previous_reply_to: self.current.identity.reply_to.clone(), reply_to: identity.reply_to.clone(),
        };
        self.current.identity = identity.clone();
        self.current.draft_snapshot = false;
        self.identity_changed = true;
        self.update_signature();
        Ok(Some(change))
    }
}

fn optional_ignore_case(left: Option<&str>, right: Option<&str>) -> bool {
    match (left, right) {
        (None, None) => true,
        (Some(left), Some(right)) => {
            let mut left = left.chars();
            let mut right = right.chars();
            loop {
                match (left.next(), right.next()) {
                    (None, None) => return true,
                    (Some(a), Some(b)) if a == b || simple_case(a) == simple_case(b) => (),
                    _ => return false,
                }
            }
        }
        _ => false,
    }
}

// JVM ignoreCase compares simple upper/lower mappings, not full case-folded
// strings (e.g. sharp-s must not match two letters). Dotted I's simple lower
// mapping is i even though Rust's full lowercase iterator also emits a dot.
fn simple_case(value: char) -> char {
    let mut uppercase = value.to_uppercase();
    let first = uppercase.next().unwrap_or(value);
    let upper = if uppercase.next().is_none() { first } else { value };
    upper.to_lowercase().next().unwrap_or(upper)
}
