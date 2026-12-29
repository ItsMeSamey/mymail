//! Pure admission policy for a future direct MySync client. Never reads
//! account storage or connects to a provider. The caller obtains the live
//! identity from the authenticated shared library, not from a request.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) struct Identity<'a> {
    pub account: &'a str,
    pub local: &'a str,
    // Nonzero identifier for the original opaque DSO client/open, not a
    // provider epoch. The actual DSO checks its socket generation internally.
    pub pass_token: u64,
}

// Only the account and local device are durable. The local opaque-open token
// belongs to this pass and must never be persisted or silently substituted.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) struct SavedBinding<'a> {
    pub account: Option<&'a str>,
    pub local: Option<&'a str>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Admission {
    Ready,
    ReviewRequired,
    Invalid,
}

fn canonical_hex(value: &str) -> bool {
    value.len() == 64 && value.bytes().all(|v| matches!(v, b'0'..=b'9' | b'a'..=b'f'))
}

impl Identity<'_> {
    fn valid(self) -> bool {
        canonical_hex(self.account) && canonical_hex(self.local)
            && self.pass_token != 0
    }
}

pub(crate) fn admit(saved: SavedBinding<'_>, live: Identity<'_>) -> Admission {
    if !live.valid()
        || saved.account.is_some_and(|v| !canonical_hex(v))
        || saved.local.is_some_and(|v| !canonical_hex(v))
        || (saved.account.is_none() && saved.local.is_some())
    {
        return Admission::Invalid;
    }
    match (saved.account, saved.local) {
        (Some(account), Some(local)) if account == live.account && local == live.local =>
            Admission::Ready,
        // Includes an old valid account without a persisted local device.
        // The original binding and pending edits remain intact until review.
        _ => Admission::ReviewRequired,
    }
}

// Call only after explicit review of this exact authenticated identity.
// A different owner or original client-open between display and acceptance invalidates
// the review. The caller must commit this binding with existing pending state.
pub(crate) fn confirm_review<'a>(reviewed: Identity<'_>, live: Identity<'a>)
    -> Option<SavedBinding<'a>>
{
    (reviewed.valid() && live.valid() && reviewed == live).then_some(SavedBinding {
        account: Some(live.account),
        local: Some(live.local),
    })
}

// Keep the mutation uncertainty independent of binding. Rebinding an owner
// or opening a fresh client is never a way to clear an unknown effect.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Pending {
    Ready,
    ReviewRequired,
    Uncertain,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Outcome {
    Applied,
    Rejected,
    Unavailable,
    TimedOutBeforeEffect,
    CancelledBeforeEffect,
    AccountChanged,
    OwnerChanged,
    Unknown,
    Internal,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Next {
    CommitAcknowledged,
    RetryAfterBackoff,
    Stop,
    ReviewOwner,
    ReconcileExact,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct Disposition {
    // None authorizes clearing just the exact acknowledged pending item.
    pub pending: Option<Pending>,
    pub next: Next,
}

pub(crate) fn can_start_write(binding: Admission, pending: Pending) -> bool {
    binding == Admission::Ready && pending == Pending::Ready
}

pub(crate) fn resolve_write(
    outcome: Outcome, admitted: Identity<'_>, current: Option<Identity<'_>>,
) -> Disposition {
    use Outcome::*;
    let same = admitted.valid() && current.is_some_and(|v| v.valid() && v == admitted);
    let retain = |pending, next| Disposition { pending: Some(pending), next };
    match outcome {
        // Internal is not a safe-retry promise. Do not convert a missing
        // response into "not applied", even if the current owner changed.
        Unknown | Internal => retain(Pending::Uncertain, Next::ReconcileExact),
        // Acknowledged on an earlier client-open, but the current owner no
        // longer matches. Preserve the exact pending operation for recovery.
        Applied if !same => retain(Pending::Uncertain, Next::ReconcileExact),
        AccountChanged | OwnerChanged => retain(Pending::ReviewRequired, Next::ReviewOwner),
        _ if !same => retain(Pending::ReviewRequired, Next::ReviewOwner),
        Applied => Disposition { pending: None, next: Next::CommitAcknowledged },
        Unavailable | TimedOutBeforeEffect => retain(Pending::Ready, Next::RetryAfterBackoff),
        Rejected | CancelledBeforeEffect => retain(Pending::Ready, Next::Stop),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    const A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const L: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const F: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const LIVE: Identity<'static> = Identity { account: A, local: L, pass_token: 1 };
    const SAVED: SavedBinding<'static> = SavedBinding { account: Some(A), local: Some(L) };
    #[test]
    fn legacy_and_unbound_require_review_and_malformed_is_invalid() {
        for saved in [SavedBinding { account: None, local: None },
            SavedBinding { account: Some(A), local: None }] {
            assert_eq!(admit(saved, LIVE), Admission::ReviewRequired);
        }
        assert_eq!(admit(SavedBinding { account: None, local: Some(L) }, LIVE), Admission::Invalid);
        assert_eq!(admit(SavedBinding { account: Some("bad"), local: None }, LIVE), Admission::Invalid);
        assert_eq!(admit(SAVED, Identity { pass_token: 0, ..LIVE }), Admission::Invalid);
    }
    #[test]
    fn fresh_pass_accepts_only_same_durable_owner() {
        assert_eq!(admit(SAVED, LIVE), Admission::Ready);
        assert_eq!(admit(SAVED, Identity { pass_token: 2, ..LIVE }), Admission::Ready);
        assert_eq!(admit(SAVED, Identity { local: F, ..LIVE }), Admission::ReviewRequired);
        assert_eq!(admit(SAVED, Identity { account: F, ..LIVE }), Admission::ReviewRequired);
    }
    #[test]
    fn explicit_review_is_exact_and_rebind_does_not_clear_uncertainty() {
        assert!(confirm_review(LIVE, LIVE) == Some(SAVED));
        assert!(confirm_review(LIVE, Identity { pass_token: 2, ..LIVE }).is_none());
        assert!(confirm_review(LIVE, Identity { local: F, ..LIVE }).is_none());
        assert!(confirm_review(LIVE, Identity { account: F, ..LIVE }).is_none());
        assert!(!can_start_write(Admission::Ready, Pending::Uncertain));
        assert!(!can_start_write(Admission::Ready, Pending::ReviewRequired));
        assert!(!can_start_write(Admission::ReviewRequired, Pending::Ready));
        assert!(can_start_write(Admission::Ready, Pending::Ready));
    }
    #[test]
    fn only_acknowledged_current_owner_clears_exact_pending() {
        let current = Some(LIVE);
        assert_eq!(resolve_write(Outcome::Applied, LIVE, current),
            Disposition { pending: None, next: Next::CommitAcknowledged });
        for replacement in [None, Some(Identity { pass_token: 2, ..LIVE }),
            Some(Identity { local: F, ..LIVE }), Some(Identity { account: F, ..LIVE })] {
            assert_eq!(resolve_write(Outcome::Applied, LIVE, replacement),
                Disposition { pending: Some(Pending::Uncertain), next: Next::ReconcileExact });
        }
    }
    #[test]
    fn unknown_owner_and_before_effect_results_are_distinct() {
        for outcome in [Outcome::Unknown, Outcome::Internal] {
            assert_eq!(resolve_write(outcome, LIVE, Some(LIVE)),
                Disposition { pending: Some(Pending::Uncertain), next: Next::ReconcileExact });
            assert_eq!(resolve_write(outcome, LIVE, None).pending, Some(Pending::Uncertain));
        }
        for outcome in [Outcome::AccountChanged, Outcome::OwnerChanged] {
            assert_eq!(resolve_write(outcome, LIVE, Some(LIVE)),
                Disposition { pending: Some(Pending::ReviewRequired), next: Next::ReviewOwner });
        }
        for outcome in [Outcome::Unavailable, Outcome::TimedOutBeforeEffect] {
            assert_eq!(resolve_write(outcome, LIVE, Some(LIVE)),
                Disposition { pending: Some(Pending::Ready), next: Next::RetryAfterBackoff });
            assert_eq!(resolve_write(outcome, LIVE, None).next, Next::ReviewOwner);
        }
        for outcome in [Outcome::Rejected, Outcome::CancelledBeforeEffect] {
            assert_eq!(resolve_write(outcome, LIVE, Some(LIVE)),
                Disposition { pending: Some(Pending::Ready), next: Next::Stop });
        }
    }
}
