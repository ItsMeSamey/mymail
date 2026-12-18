//! Split-phase outgoing provider boundary. The account owner claims a live row
//! and calls its transport once. A report can only settle that exact attempt:
//! no effect here can invoke a transport, including on failed receipt writes.

pub mod coordination;
pub mod journal;

/// Read the journal first. Only ReadQueue permits consulting the older queue
/// state; subsequent observations may need message or account I/O.
#[derive(Clone, Copy)]
pub enum Observation {
    NoSubmission, Submitting, Accepted,
    Ready, Paused, Exhausted, Error,
    Draft(bool), AuthenticationProblem(bool),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum Recovery {
    Skip, Unconfirmed, File, ReadQueue, ShowExhausted, ShowError,
    CheckDraft, CheckAuthentication, RequireAuthentication, PrepareClaim,
}

/// A deferred filing carries Some(attempt_matches), never permission to send.
/// PrepareClaim still requires a live, atomically claimed row before any I/O
/// with the outgoing provider.
#[must_use]
pub const fn recover(observed: Observation, deferred_filing: Option<bool>) -> Recovery {
    use Observation::*;
    use Recovery::*;
    match (observed, deferred_filing) {
        (Accepted, None | Some(true)) => File,
        (_, Some(_)) => Skip,
        (Submitting, None) => Unconfirmed,
        (NoSubmission, None) => ReadQueue,
        (Paused | Draft(true), None) => Skip,
        (Exhausted, None) => ShowExhausted,
        (Error, None) => ShowError,
        (Ready, None) => CheckDraft,
        (Draft(false), None) => CheckAuthentication,
        (AuthenticationProblem(true), None) => RequireAuthentication,
        (AuthenticationProblem(false), None) => PrepareClaim,
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProviderReport {
    Accepted,
    Unconfirmed,
    Authentication,
    Certificate,
    Rejected { permanent: bool },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct AttemptWindow {
    pub charged: i32,
    pub limit: i32,
}

/// Stable wire order. KeepClaim is also the recovery state after any failed
/// transaction. Only MarkAccepted committed to storage permits local filing.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Receipt {
    KeepClaim = 0,
    MarkAccepted,
    RefundAuthentication,
    RefundCertificate,
    PermanentError,
    ReadAttempts,
    Ready,
    Exhausted,
}

impl ProviderReport {
    /// Start with no window. Only ReadAttempts asks the owner to re-enter
    /// with the charged count inside its rejection transaction. A technical
    /// failure, even one labelled permanent, is not evidence of non-delivery.
    #[must_use]
    pub fn receipt(self, window: Option<AttemptWindow>) -> Receipt {
        match self {
            Self::Accepted => Receipt::MarkAccepted,
            Self::Unconfirmed => Receipt::KeepClaim,
            Self::Authentication => Receipt::RefundAuthentication,
            Self::Certificate => Receipt::RefundCertificate,
            Self::Rejected { permanent: true } => Receipt::PermanentError,
            Self::Rejected { permanent: false } => match window {
                None => Receipt::ReadAttempts,
                Some(w) if w.charged >= w.limit => Receipt::Exhausted,
                Some(_) => Receipt::Ready,
            },
        }
    }
}

/// Stable Android wire values. The caller holds the matching row and attempt.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Filing {
    SaveToSent = 1,
    MarkDiscard = 2,
    ResumeCleanup = 3,
}

/// Once cleanup is durable, a change in account settings cannot revive a Sent
/// move: an earlier cleanup may already have unlinked attachments.
pub const fn accepted_filing(discard_requested: bool, has_sent_folder: bool, upload_sent: bool) -> Filing {
    if discard_requested {
        Filing::ResumeCleanup
    } else if has_sent_folder && upload_sent {
        Filing::SaveToSent
    } else {
        Filing::MarkDiscard
    }
}
