//! Retained message loading: reader, metadata, ordinary source and complete editable draft.
//! No JNI references or account identifiers. Owners report *identity* facts, never UID
//! approximations. The returned state must be published before executing its effect;
//! AndroidX restart/init, header delivery and download callbacks can all re-enter.

// Selected view startup only. The main-thread host compares the exact account
// lookup job, root view, reader parent and selected reference before ending a
// probe. These are lifetime facts, not native references.
const fn selected_start(phase: u8, event: usize, found: bool) -> u8 {
    const IDLE: u8 = 0;
    const LOOKUP: u8 = 1;
    const UNAVAILABLE: u8 = 2;
    const ATTACHED: u8 = 3;

    // Low two bits are the phase. Remaining bits are one host instruction.
    const FIND: u8 = 1 << 2;
    const ATTACH: u8 = 2 << 2;
    const SHOW_FAILURE: u8 = 3 << 2;
    const START_AGAIN: u8 = 4 << 2;
    const RETRY_LOADER: u8 = 5 << 2;

    match (event, phase, found) {
        (0, IDLE, true) | (1, LOOKUP, true) => ATTACHED | ATTACH,
        (0, IDLE, false) => LOOKUP | FIND,
        (1, LOOKUP, false) => UNAVAILABLE | SHOW_FAILURE,
        (2, LOOKUP, _) | (4, _, _) => IDLE,
        (3, UNAVAILABLE, _) => IDLE | START_AGAIN,
        (3, _, _) => phase | RETRY_LOADER,
        _ => phase,
    }
}

const fn selected_start_plans() -> [u8; 40] {
    let mut out = [0; 40];
    let mut i = 0;
    while i < out.len() {
        out[i] = selected_start(((i / 2) % 4) as u8, i / 8, i % 2 != 0);
        i += 1;
    }
    out
}

pub static SELECTED_START_PLANS: [u8; 40] = selected_start_plans();

const SELECTED: i32 = 1;
const METADATA: i32 = 2;
const COMPLETE: i32 = 4;
const HTML_ONLY: i32 = 8;
const RETIRED: i32 = 16;
const REQUESTED: i32 = 32;
const FINISHED: i32 = 64;
const PERSIST: i32 = HTML_ONLY | RETIRED;

// Wire values pinned in ReaderLoad. Low byte is an effect, not part of the next state.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
enum Effect {
    Ignore, Load, Failed, Deliver, ProbePartial, DownloadFull, DownloadPartial,
    MetadataFull, MetadataPartial, ResolveProvider, Decode, ProcessCrypto,
    ProbeDecoder, Retry, NotFound, NetworkError, CacheSubject, DecodeFailed,
    Prepared,
}

// Ordered AndroidX operations occupy bytes 2..6, first operation first. No
// retained native pointers: re-entrant effects must see the new state and
// nested effects must not overwrite the outer invocation's command sequence.
#[derive(Clone, Copy)]
#[repr(u8)]
enum Host {
    DestroyLocal = 1, DestroyDecoder, ClearCrypto, CancelCrypto, DetachCrypto,
    ForgetCrypto, ForgetAnnotations, Release, ReuseLocal, ReplaceLocal, ReuseDecoder,
    ReplaceDecoder, Resolve, ReportCryptoFailure, DestroyOwner, ReloadLocal,
}

use Host::*;
const DISCARD: &[Host] = &[DestroyLocal, DestroyDecoder, ClearCrypto];

pub fn transition(state: i32, event: i32, a: bool, b: bool, c: bool) -> i64 {
    if (22..=25).contains(&event) {
        return i64::from(local_flight(state, event - 22, a, b));
    }
    use Effect::*;
    if !(0..=127).contains(&state)
        || (state & COMPLETE == 0 && state & (REQUESTED | FINISHED) != 0)
        || (state & METADATA != 0 && state & COMPLETE != 0)
    {
        return -1;
    }
    let complete = state & COMPLETE != 0;
    let mut next = state;
    let mut commands: &[Host] = &[];
    let effect = match event {
        // Selected / ordinary ownership is assigned before account resolution.
        0 => {
            next = if a { state | SELECTED } else { state & !SELECTED };
            Ignore
        }
        // Begin: draft, account resolved. Plain preference and retirement survive a restart.
        1 => {
            next = state & (PERSIST | SELECTED);
            if a { next |= COMPLETE; }
            if a && !b { Failed } else { Load }
        }
        2 => {
            next = state & PERSIST | METADATA;
            Load
        }
        // Format change: has plain request, live source. Keep the existing extraction
        // until there is a decoder to replace, even when annotations are still pending.
        3 => {
            next = if a { state & !HTML_ONLY } else { state | HTML_ONLY };
            if state != next && b { ProbeDecoder } else { Ignore }
        }
        4 if state & HTML_ONLY == 0 && a => ProbeDecoder, // Exact plain retry owner
        5 if a && b => { // Matching loader and a previous failed result
            commands = &[ReplaceDecoder];
            Retry
        }
        6 => {
            next |= RETIRED;
            commands = &[DestroyLocal, DestroyDecoder, ClearCrypto, DestroyOwner];
            Ignore
        }
        // Local completion: present, selected tombstone, same object.
        7 if !a || (state & SELECTED != 0 && b) => Failed,
        7 if !c => Deliver,
        // After the header callback recheck the owner, then read FULL. Editable drafts
        // with an incomplete body never inspect PARTIAL, expose a partial body or retry a completed fetch.
        8 if complete && !a => {
            if state & FINISHED != 0 { Failed }
            else if state & REQUESTED != 0 { Ignore }
            else {
                next |= REQUESTED;
                DownloadFull
            }
        }
        8 => ProbePartial,
        9 if complete && !a => Failed, // inconsistent continuation: fail closed
        9 if !a && !b => DownloadPartial,
        9 if state & METADATA != 0 => if a { MetadataFull } else { MetadataPartial },
        9 => ResolveProvider,
        10 => if a { ProcessCrypto } else { Decode },
        // Deferred download event: attached exact reference, success, not found.
        11 if a && b => {
            if complete { next |= FINISHED; }
            commands = &[DestroyLocal, DestroyDecoder, ClearCrypto, ReloadLocal];
            Load
        }
        11 if a => if c { NotFound } else { NetworkError },
        // Current decoder, same last loader, same result (including null).
        12 if a && !(b && c) => Deliver,
        // Present, encrypted subject, same non-null source.
        13 if !a => DecodeFailed,
        13 if !b => Deliver,
        13 if c => CacheSubject,
        // Initial prepared body is only offered to a selected, unannotated decoder;
        // the host must recheck the live provider and consume the exact retained body.
        14 if state & SELECTED != 0 && a && !b => Prepared,
        // Explicit retries replace the source *after* destroying the retained
        // loaders. A new local loader, in contrast, clears crypto before decode.
        15 => {
            commands = DISCARD;
            if a { Retry } else { Failed }
        }
        16 => {
            commands = &[ClearCrypto, DestroyDecoder, Resolve];
            Ignore
        }
        17 => {
            commands = &[CancelCrypto, Release];
            Ignore
        }
        18 => {
            commands = &[DestroyDecoder, DetachCrypto, Release];
            Ignore
        }
        19 if a && state & RETIRED == 0 => {
            commands = &[ClearCrypto, ForgetCrypto, DestroyDecoder, ForgetAnnotations, ReportCryptoFailure];
            Ignore
        }
        20 => {
            commands = if a { &[ReuseLocal] } else { &[ClearCrypto, DestroyDecoder, ReplaceLocal] };
            Ignore
        }
        21 => {
            commands = if a { &[ReuseDecoder] } else { &[ReplaceDecoder] };
            Ignore
        }
        4 | 5 | 7 | 11 | 12 | 13 | 14 | 19 => Ignore,
        _ => return -1,
    };
    let queue = commands.iter().rev().fold(0_i64, |word, &op| (word << 8) | op as i64);
    (queue << 16) | i64::from((next << 8) | effect as i32)
}

/// The immutable read plan travels with the retained LocalMessageLoader, not
/// the creating Fragment. Metadata is a query choice, *not* a reuse-key field.
pub fn read_plan(metadata: bool, draft: bool, selected: bool) -> i32 {
    let query = if metadata { 1 } else if draft { 2 } else if selected { 3 } else { 0 };
    query | ((draft as i32) << 2) | ((selected as i32) << 3)
}

/// Start after synchronous cached delivery and takeContentChanged(). An eager
/// FutureTask is never reclaimed after forceLoad, even if the prior result was null.
pub fn start(changed: bool, cached: bool, requested: bool) -> i32 {
    if changed { 1 } else if cached { 0 } else if requested { 1 } else { 2 }
}

/// Retained local loader lifecycle. Only Android owns the actual Future, source
/// and callbacks. The low byte is an ordered one-shot effect, not a latch.
fn local_flight(state: i32, event: i32, a: bool, b: bool) -> i32 {
    const FORCED: i32 = 1;
    const FORCE_MARKED: i32 = 2;
    match event {
        0 => (state << 8) | start(a, b, state & FORCED != 0),
        1 if a && state & FORCE_MARKED == 0 => ((state | FORCED | FORCE_MARKED) << 8) | 3,
        1 => (state | FORCED) << 8,
        2 if a => (state << 8) | 4, // Only selected owns cancellation of the pending eager Future.
        3 if a && b => (state << 8) | 4, // Selected cancellation is not a missing message result.
        _ => state << 8,
    }
}

pub fn decoder_matches(same_source: bool, same_annotations: bool, plain: bool, requested: bool, formatted: bool) -> bool {
    same_source && same_annotations && (!plain || requested || formatted)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_force_is_sticky_trace_is_once_and_only_selected_cancel_can_claim() {
        let step = |phase, event, a, b| transition(phase, event, a, b, false);
        assert_eq!(step(0, 22, false, false), 2);
        assert_eq!(step(0, 23, false, false), 0x100);
        assert_eq!(step(1, 22, false, false), 0x101);
        assert_eq!(step(1, 22, false, true), 0x100);
        assert_eq!(step(1, 22, true, true), 0x101);
        assert_eq!(step(1, 24, false, false), 0x100);
        assert_eq!(step(1, 24, true, false), 0x104);
        assert_eq!(step(1, 25, false, true), 0x100);
        assert_eq!(step(1, 25, true, false), 0x100);
        assert_eq!(step(1, 25, true, true), 0x104);
        assert_eq!(step(0, 23, true, false), 0x303);
        assert_eq!(step(3, 23, true, false), 0x300);
    }

    // Numeric expectations also pin the independently compiled Android wire contract.
    #[test]
    fn draft_fetch_is_single_shot_until_a_new_start() {
        let begin = transition(0, 1, true, true, false);
        assert_eq!(begin, (4 << 8) | 1);
        let pending = transition((begin >> 8) as i32, 8, false, false, false);
        assert_eq!(pending, (36 << 8) | 5);
        assert_eq!(transition(36, 8, false, false, false), 36 << 8);
        assert_eq!(transition(36, 11, false, true, false), 36 << 8);
        assert_eq!(transition(36, 11, true, false, true), (36 << 8) | 14);
        assert_eq!(transition(36, 11, true, false, false), (36 << 8) | 15);
        assert_eq!(transition(36, 11, true, true, false), (0x10_03_02_01_i64 << 16) | (100 << 8) | 1);
        assert_eq!(transition(100, 8, false, false, false), (100 << 8) | 2);
        assert_eq!(transition(100, 8, true, false, false), (100 << 8) | 4);
        assert_eq!(transition(100, 9, true, false, false), (100 << 8) | 9);
        assert_eq!(transition(100, 1, true, false, false), (4 << 8) | 2);
        assert_eq!(transition(100, 1, false, false, false), 1);
    }

    #[test]
    fn selected_metadata_and_format_ownership() {
        assert_eq!(transition(0, 0, true, false, false), 1 << 8);
        assert_eq!(transition(1, 7, true, true, false), (1 << 8) | 2);
        assert_eq!(transition(1, 7, true, false, true), 1 << 8);
        assert_eq!(transition(1, 14, true, false, false), (1 << 8) | 18);
        assert_eq!(transition(1, 14, true, true, false), 1 << 8);
        assert_eq!(transition(1, 3, false, true, false), (9 << 8) | 12);
        assert_eq!(transition(9, 3, false, true, false), 9 << 8);
        assert_eq!(transition(9, 4, true, false, false), 9 << 8);
        assert_eq!(transition(9, 2, false, false, false), (10 << 8) | 1);
        assert_eq!(transition(10, 9, false, false, false), (10 << 8) | 6);
        assert_eq!(transition(10, 9, false, true, false), (10 << 8) | 8);
        assert_eq!(transition(10, 9, true, false, false), (10 << 8) | 7);
        assert_eq!(transition(10, 6, false, false, false), (0x0f_03_02_01_i64 << 16) | (26 << 8));
        assert_eq!(transition(26, 1, false, true, false), (24 << 8) | 1);
    }

    #[test]
    fn retained_result_requires_exact_owner_and_delivers_first_null() {
        assert_eq!(transition(0, 12, true, false, true), 3);
        assert_eq!(transition(0, 12, true, true, true), 0);
        assert_eq!(transition(0, 12, false, false, false), 0);
        assert_eq!(transition(0, 13, false, false, false), 17);
        assert_eq!(transition(0, 13, true, true, false), 0);
        assert_eq!(transition(0, 13, true, true, true), 16);
        assert_eq!(transition(0, 13, true, false, false), 3);
        assert_eq!(transition(0, 4, true, false, false), 12);
        assert_eq!(transition(0, 5, true, true, false), (12 << 16) | 13);
        assert_eq!(transition(0, 5, true, false, false), 0);
        assert!(!decoder_matches(true, true, true, false, false));
        assert!(decoder_matches(true, true, true, false, true));
        assert!(!decoder_matches(true, false, false, true, true));
        assert!(!decoder_matches(false, true, false, true, true));
    }

    #[test]
    fn retained_queries_and_invalid_states() {
        assert_eq!(read_plan(false, false, false), 0);
        assert_eq!(read_plan(false, false, true), 11);
        assert_eq!(read_plan(false, true, true), 14);
        assert_eq!(read_plan(true, true, true), 13);
        assert_eq!(start(false, true, false), 0);
        assert_eq!(start(true, true, false), 1);
        assert_eq!(start(false, false, true), 1);
        assert_eq!(start(false, false, false), 2);
        for state in [-1, 6, 32, 64, 128] {
            assert_eq!(transition(state, 8, false, false, false), -1);
        }
        assert_eq!(transition(0, 22, false, false, false), -1);
    }

    #[test]
    fn lifecycle_keeps_order_and_retains_only_the_correct_owner() {
        let ops = |event, owned| transition(0, event, owned, false, false) >> 16;
        assert_eq!(ops(15, true), 0x03_02_01);
        assert_eq!(ops(16, false), 0x0d_02_03);
        assert_eq!(ops(17, false), 0x08_04);
        assert_eq!(ops(18, false), 0x08_05_02);
        assert_eq!(ops(19, true), 0x0e_07_02_06_03);
        assert_eq!(ops(19, false), 0);
        assert_eq!(transition(RETIRED, 19, true, false, false), 16 << 8);
        assert_eq!(ops(20, true), 9);
        assert_eq!(ops(20, false), 0x0a_02_03);
        assert_eq!(ops(21, true), 11);
        assert_eq!(ops(21, false), 12);
    }
}
