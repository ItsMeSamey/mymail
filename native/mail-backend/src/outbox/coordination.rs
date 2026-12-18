//! Outbox coordination is an observation table, not a send queue. The owner
//! holds the row, checks its identity and supplies the exact journal proof.
//! No identifiers, account data or credentials cross the platform boundary.
use super::{accepted_filing, recover, Observation::*};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum Release { Drop, KeepIntent, FileAccepted }

/// An additional hold may intercept a previously deferred filing. Preserve
/// its original attempt ID or drop it. Never promote a filing to a send.
pub const fn release(selected: bool, restored: bool, receipt_matches: bool, filing: bool) -> Release {
    if !selected {
        Release::KeepIntent
    } else if receipt_matches {
        Release::FileAccepted
    } else if restored && !filing {
        Release::KeepIntent
    } else {
        Release::Drop
    }
}

#[derive(Clone, Copy)]
pub enum Intent { Scan, Deferred, Filing }
#[derive(Clone, Copy)]
pub enum Row { Missing, Reused, Deleted, Live }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum Visit { Skip, Incomplete, Destroy, ReadJournal, FileOnly }

pub const fn visit(intent: Intent, row: Row) -> Visit {
    match (intent, row) {
        (_, Row::Missing) => Visit::Skip,
        (_, Row::Reused) => Visit::Incomplete,
        (Intent::Scan, Row::Deleted) => Visit::Destroy,
        (_, Row::Deleted) => Visit::Skip,
        (Intent::Filing, Row::Live) => Visit::FileOnly,
        (_, Row::Live) => Visit::ReadJournal,
    }
}

#[derive(Clone, Copy)]
pub enum Journal { Empty, Submitting, Accepted, Discard }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum Status { CheckPaused, Sending, Unconfirmed, Sent, Cleanup }

pub const fn status(journal: Journal, owned: bool) -> Status {
    match journal {
        Journal::Accepted => Status::Sent,
        Journal::Discard => Status::Cleanup,
        _ if owned => Status::Sending,
        Journal::Submitting => Status::Unconfirmed,
        Journal::Empty => Status::CheckPaused,
    }
}

/// The caller confirms only an uncertain submission, never an accepted one.
pub const fn recover_draft(journal: Journal, confirmed_uncertain: bool) -> bool {
    matches!((journal, confirmed_uncertain), (Journal::Empty, false) | (Journal::Submitting, true))
}

// Each table is compiled once. The host reads all 69 bytes once per controller,
// including before it acquires the first UI-delete hold, never while releasing it.
pub static PLAN: [u8; 69] = {
    let journal = [NoSubmission, Submitting, Accepted];
    let expectation = [None, Some(false), Some(true)];
    let queue = [Ready, Paused, Exhausted, Error, Draft(false), Draft(true),
                 AuthenticationProblem(false), AuthenticationProblem(true)];
    let intents = [Intent::Scan, Intent::Deferred, Intent::Filing];
    let rows = [Row::Missing, Row::Reused, Row::Deleted, Row::Live];
    let receipts = [Journal::Empty, Journal::Submitting, Journal::Accepted, Journal::Discard];
    let mut plan = [0; 69];
    let mut i = 0;
    while i < plan.len() {
        plan[i] = match i {
            0..=8 => recover(journal[i % 3], expectation[i / 3]) as u8,
            9..=16 => recover(queue[i - 9], None) as u8,
            17..=24 => {
                let f = i - 17;
                accepted_filing(f & 4 != 0, f & 2 != 0, f & 1 != 0) as u8
            }
            25..=40 => {
                let f = i - 25;
                release(f & 1 != 0, f & 2 != 0, f & 4 != 0, f & 8 != 0) as u8
            }
            41..=52 => visit(intents[(i - 41) / 4], rows[(i - 41) % 4]) as u8,
            53..=60 => status(receipts[(i - 53) % 4], i >= 57) as u8,
            _ => recover_draft(receipts[(i - 61) % 4], i >= 65) as u8,
        };
        i += 1;
    }
    plan
};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_reheld_filing_must_never_become_an_ordinary_scan() {
        for restored in [false, true] {
            assert_eq!(release(true, restored, false, true), Release::Drop);
            assert_eq!(release(true, restored, true, true), Release::FileAccepted);
            assert_eq!(release(false, restored, false, true), Release::KeepIntent);
        }
        for row in [Row::Missing, Row::Reused, Row::Deleted, Row::Live] {
            assert!(!matches!(visit(Intent::Filing, row), Visit::Destroy | Visit::ReadJournal));
        }
        assert_eq!(PLAN[25 + 1 + 2 + 8], Release::Drop as u8);
        assert_eq!(PLAN[41 + 8 + 3], Visit::FileOnly as u8);
    }

    #[test]
    fn only_an_explicit_restore_releases_a_selected_delivery() {
        assert_eq!(release(true, false, false, false), Release::Drop);
        assert_eq!(release(true, true, false, false), Release::KeepIntent);
        assert_eq!(release(true, false, true, false), Release::FileAccepted);
        assert_eq!(visit(Intent::Deferred, Row::Deleted), Visit::Skip);
        assert_eq!(visit(Intent::Scan, Row::Deleted), Visit::Destroy);
        assert_eq!(visit(Intent::Scan, Row::Reused), Visit::Incomplete);
    }

    #[test]
    fn accepted_proof_overrides_a_busy_owner_and_excludes_draft_recovery() {
        for flag in [true, false] {
            assert_eq!(status(Journal::Accepted, flag), Status::Sent);
            assert_eq!(status(Journal::Discard, flag), Status::Cleanup);
            assert!(!recover_draft(Journal::Accepted, flag));
            assert!(!recover_draft(Journal::Discard, flag));
            assert_eq!(recover_draft(Journal::Submitting, flag), flag);
            assert_eq!(recover_draft(Journal::Empty, flag), !flag);
        }
        assert_eq!(status(Journal::Submitting, true), Status::Sending);
        assert_eq!(status(Journal::Submitting, false), Status::Unconfirmed);
        assert_eq!(status(Journal::Empty, false), Status::CheckPaused);
    }
}
