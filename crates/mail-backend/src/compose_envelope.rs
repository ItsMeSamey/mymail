//! Portable composer format and sender display policy. Callers own identities,
//! localized labels and message I/O; none of these decisions rewrite draft data.

use alloc::borrow::Cow;

/// The editor owns one deferred source key. Moving an active draft takes
/// precedence over a prior handoff, even if that prior key matches the target.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DraftHandoff { KeepPrevious, ParkActive, RecoverPrevious }

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SenderChange {
    IdentityOnly,
    Switch { draft: DraftHandoff, detach_reference: bool, replace: bool },
}

pub fn sender_change(
    same_account: bool, editing: bool, dirty: bool, active: bool,
    previous: bool, previous_matches: bool,
) -> SenderChange {
    if same_account { return SenderChange::IdentityOnly; }
    let draft = if active { DraftHandoff::ParkActive }
        else if previous && previous_matches { DraftHandoff::RecoverPrevious }
        else { DraftHandoff::KeepPrevious };
    SenderChange::Switch {
        draft, detach_reference: editing, replace: dirty || active || previous,
    }
}

/// A restored sender contains no account-only fields. Presence, not content,
/// marks edits: even an explicitly empty HTML signature requests a preview.
pub struct SenderPresentation {
    pub changed: bool,
    pub signature_changed: bool,
    pub enabled: bool,
    pub html: bool,
    pub preview: bool,
}

pub fn sender_presentation(
    name: bool, email: bool, signature_override: Option<bool>,
    enabled: bool, fallback_html: bool, fallback_present: bool,
) -> SenderPresentation {
    let signature_changed = signature_override.is_some();
    let enabled = signature_changed || enabled;
    let html = signature_override.unwrap_or(fallback_html);
    SenderPresentation {
        changed: name || email, signature_changed, enabled, html,
        preview: enabled && html && (signature_changed || fallback_present),
    }
}

#[test]
fn missing_and_empty_signatures_are_different() {
    let missing = sender_presentation(false, false, None, true, true, false);
    assert!(missing.enabled && missing.html && !missing.preview && !missing.changed);
    let empty = sender_presentation(true, false, Some(true), false, false, false);
    assert!(empty.changed && empty.signature_changed && empty.enabled && empty.preview);
    let plain = sender_presentation(false, true, Some(false), true, true, true);
    assert!(plain.changed && plain.enabled && !plain.html && !plain.preview);
    assert!(!sender_presentation(false, false, None, false, true, true).preview);
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ComposeFormat {
    Text,
    Html,
}

/// A hidden plain-text quote does not force text format. The caller supplies
/// any independent plain-text requirement; this policy does not choose it.
pub fn compose_format(
    quote_included: bool,
    quote_requires_text: bool,
    requires_text: bool,
) -> ComposeFormat {
    if requires_text || (quote_included && quote_requires_text) {
        ComposeFormat::Text
    } else {
        ComposeFormat::Html
    }
}

/// Display the trimmed address only. Return `None` for the caller's localized
/// missing-address label. Do not use this projection to compare identities.
pub fn sender_address_label(email: Option<&str>) -> Option<&str> {
    // Kotlin/JVM trim uses Character.isWhitespace || Character.isSpaceChar.
    // In particular it trims NBSP and the four information separators, not NEL.
    let value = email?.trim_matches(|c: char| matches!(c,
        '\t'..='\r' | '\u{001c}'..=' ' | '\u{00a0}' | '\u{1680}' |
        '\u{2000}'..='\u{200a}' | '\u{2028}'..='\u{2029}' |
        '\u{202f}' | '\u{205f}' | '\u{3000}'
    ));
    (!value.is_empty()).then_some(value)
}

/// Minimal projection used when displaying a draft's restored sender.
/// Distinct live identities may share these fields.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct SenderAddress<'a, AccountId> {
    pub account_id: AccountId,
    pub email: Option<&'a str>,
    pub name: Option<&'a str>,
}

/// Highlight the live choice only when precisely one eligible choice matches a
/// restored draft snapshot. The caller supplies the live option sequence in
/// display order, deduplicated by full identity. Return an index into that same
/// sequence, or leave the snapshot selected if none or more than one match.
pub fn draft_sender_option<'a, AccountId: PartialEq>(
    snapshot: SenderAddress<'a, AccountId>,
    choices: impl IntoIterator<Item = SenderAddress<'a, AccountId>>,
) -> Option<usize> {
    let mut matched = None;
    for (index, choice) in choices.into_iter().enumerate() {
        if choice.account_id == snapshot.account_id
            && choice.email == snapshot.email
            && choice.name.unwrap_or_default() == snapshot.name.unwrap_or_default()
            && sender_address_label(choice.email).is_some()
        {
            if matched.is_some() {
                return None;
            }
            matched = Some(index);
        }
    }
    matched
}

/// Match the compose builder's subject projection on Unicode text: remove CR
/// and LF individually, preserving all other characters and spacing.
pub fn unfold_subject(subject: &str) -> Cow<'_, str> {
    if subject.bytes().any(|b| matches!(b, b'\r' | b'\n')) {
        Cow::Owned(subject.chars().filter(|c| !matches!(c, '\r' | '\n')).collect())
    } else {
        Cow::Borrowed(subject)
    }
}
