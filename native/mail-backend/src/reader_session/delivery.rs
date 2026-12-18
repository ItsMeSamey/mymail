//! Arbitrate full-message replacement and format delivery for one reader.
//! The adapter owns the actual header and body references. Identity facts
//! use reference equality, not a UID, a shared subject, or a row position.

const PENDING: u64 = 1;
const FAILED: u64 = 2;

// Wire order: DeliveryOutcome. The low byte is a one-shot effect, never state.
#[repr(u8)]
enum Outcome {
    Ignore, Download, InlineFailure, LoadFailure, HoldHeader, BindHeader,
    FailRemainder, RestoreThenFail, Show, Replace, FormatFailure, ShowFailure,
}

fn step(next: u64, effect: Outcome) -> u64 {
    (next << 8) | effect as u64
}

/// State is idle, pending, or failed with a lossless 32-bit platform reason.
/// No view or message survives here. Restoration can re-enter the host: only
/// the subsequent DownloadFailed event may settle an inline failure.
pub fn transition(state: u64, event: i32, facts: i32, reason: i32) -> u64 {
    use Outcome::*;
    let bound = facts & 1 != 0;
    let incomplete = facts & 2 != 0;
    let replacement = facts & 4 != 0;
    let replacement_result = replacement && facts & 8 != 0;
    let requested = facts & 16 != 0;
    let format_owner = requested && facts & 32 != 0;
    let same_message = facts & 64 != 0;
    let has_plain = facts & 128 != 0;
    let pending = state & PENDING != 0;
    let awaiting = pending && incomplete;

    match event {
        // Click: the host checks selection before publishing this transition.
        0 if !pending && incomplete => step(PENDING, Download),
        // DownloadFailed (network, not found, or a second-stage failure).
        1 if awaiting => step(FAILED | ((reason as u32 as u64) << 2), InlineFailure),
        1 if !bound => step(state, LoadFailure),
        // Header: hold a replacement without rebinding or marking it opened.
        2 if awaiting => step(state, HoldHeader),
        2 => step(state & PENDING, BindHeader),
        // HeaderFailed: retire any pending conversion before reporting failure.
        3 if awaiting && requested => step(state, RestoreThenFail),
        3 if awaiting => step(state, FailRemainder),
        3 => step(state, LoadFailure),
        // Decoded: only a matching replacement completes a pending fetch.
        4 if !pending => step(state, Show),
        4 if replacement_result => step(0, Replace),
        4 if !replacement && format_owner && same_message && has_plain => step(state, Show),
        // DecodeFailed: the replacement wins even when it is also the source
        // of a format request. A partial-body failure never ends the fetch.
        5 if awaiting && replacement_result && format_owner => step(state, RestoreThenFail),
        5 if awaiting && replacement_result => step(state, FailRemainder),
        5 if format_owner && same_message => step(state, FormatFailure),
        5 if awaiting || state & FAILED != 0 && same_message => step(state, Ignore),
        5 if !bound => step(state, LoadFailure),
        5 => step(state, ShowFailure),
        _ => step(state, Ignore),
    }
}
