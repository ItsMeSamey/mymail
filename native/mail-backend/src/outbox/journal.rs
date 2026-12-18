//! Single-owner Outbox journal. The caller holds its existing SQLite writer
//! throughout. Only statement results cross back here, never tokens or mail.
use super::{AttemptWindow, ProviderReport, Receipt};

// The same row must still be live in the local queue. A recycled folder
// number, moved message or stale UID cannot claim or release a delivery.
macro_rules! live {
    () => { "SELECT 1 FROM messages m JOIN folders f ON f.id=m.folder_id
 WHERE m.id=? AND m.folder_id=? AND m.uid=? AND m.deleted=0 AND m.empty=0
 AND f.type='outbox' AND f.local_only=1" };
}

pub const READ: [&str; 5] = [
    "SELECT send_state,number_of_send_attempts,error_timestamp,error FROM outbox_state WHERE message_id=?",
    "SELECT attempt_id,disposition,discard_requested FROM outbox_submission WHERE message_id=?",
    "SELECT m.id,m.uid FROM messages m JOIN folders f ON f.id=m.folder_id
 WHERE m.folder_id=? AND f.type='outbox' AND f.local_only=1 AND m.empty=0 ORDER BY m.date DESC",
    "SELECT 1 FROM outbox_state WHERE message_id=? AND send_state='paused_for_delete'",
    live!(),
];

// The first message ID is the queue row; the second selects that same message.
macro_rules! unowned {
    ($change:literal) => {
        concat!("UPDATE outbox_state SET ", $change, " AND EXISTS (", live!(), ")
 AND NOT EXISTS (SELECT 1 FROM outbox_submission WHERE message_id=outbox_state.message_id)")
    };
}
const CLAIM: &str = unowned!("send_state='error',number_of_send_attempts=number_of_send_attempts+1,
 error_timestamp=?,error='Delivery could not be confirmed' WHERE message_id=? AND send_state='ready'
 AND number_of_send_attempts BETWEEN 0 AND 2147483646");
const PAUSE: &str = unowned!("send_state='paused_for_delete' WHERE message_id=? AND send_state='ready'");
const RESUME: &str = unowned!("send_state='ready' WHERE message_id=? AND send_state='paused_for_delete'");

/// Bindings are local message (m), folder (f), UID (u), attempt (a), time (t)
/// and nullable rejection text (e). Only a claim/pause race can return false.
/// None requires rollback; no branch authorizes a transport call or replay.
pub fn write(
    op: i32, limit: i32, mut run: impl FnMut(&str, &str) -> Option<i64>,
) -> Option<bool> {
    let one = |n: i64| (n == 1).then_some(());
    let changed = |n: i64| match n { 0 => Some(false), 1 => Some(true), _ => None };
    match op {
        8 => {
            if !changed(run(CLAIM, "tmmfu")?)? { return Some(false); }
            one(run("INSERT INTO outbox_submission(message_id,attempt_id,disposition) VALUES(?,?,'submitting')", "ma")?)?;
        }
        9 | 10 => return changed(run(if op == 9 { PAUSE } else { RESUME }, "mmfu")?),
        11 => one(run("UPDATE outbox_submission SET discard_requested=1
 WHERE message_id=? AND attempt_id=? AND disposition='accepted'", "ma")?)?,
        12 => {
            // Destroy/move may already have removed the row by FK cascade.
            changed(run("DELETE FROM outbox_state WHERE message_id=? AND EXISTS (
 SELECT 1 FROM outbox_submission WHERE message_id=outbox_state.message_id AND attempt_id=? AND disposition='accepted')", "ma")?)?;
        }
        13 => one(run("INSERT INTO outbox_state(message_id,send_state)
 SELECT m.id,'ready' FROM messages m JOIN folders f ON f.id=m.folder_id WHERE m.id=?
 AND f.local_only=1 AND f.type='outbox' AND m.deleted=0 AND m.empty=0", "m")?)?,
        // Only initial, authoritative Receipt codes. Neither KeepClaim nor
        // precomputed Ready/Exhausted can be supplied to settle an attempt.
        1 => {
            one(run("UPDATE outbox_submission SET disposition='accepted'
 WHERE message_id=? AND attempt_id=? AND disposition='submitting'", "ma")?)?;
            one(run("UPDATE outbox_state SET error='Message sent. Sent copy is pending.' WHERE message_id=?", "m")?)?;
        }
        2..=5 => {
            one(run("DELETE FROM outbox_submission WHERE message_id=? AND attempt_id=? AND disposition='submitting'", "ma")?)?;
            let (sql, params) = match op {
                2 | 3 => ("UPDATE outbox_state SET number_of_send_attempts=number_of_send_attempts-1,
 send_state='ready',error_timestamp=0,error=NULL WHERE message_id=? AND number_of_send_attempts>0", "m"),
                4 => ("UPDATE outbox_state SET send_state='error',error_timestamp=?,error=? WHERE message_id=?", "tem"),
                _ => {
                    let charged = i32::try_from(run("SELECT number_of_send_attempts FROM outbox_state WHERE message_id=?", "m")?).ok()?;
                    if charged < 1 || limit < 1 { return None; }
                    let rejection = ProviderReport::Rejected { permanent: false };
                    match rejection.receipt(Some(AttemptWindow { charged, limit })) {
                        Receipt::Exhausted => ("UPDATE outbox_state SET send_state='retries_exceeded',error_timestamp=?,error=NULL WHERE message_id=?", "tm"),
                        Receipt::Ready => ("UPDATE outbox_state SET send_state='ready',error_timestamp=0,error=NULL WHERE message_id=?", "m"),
                        _ => return None,
                    }
                }
            };
            one(run(sql, params)?)?;
        }
        _ => return None,
    }
    Some(true)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_stale_or_ambiguous_receipt_cannot_reopen_the_queue() {
        for op in [0, 6, 7, 14] {
            assert_eq!(write(op, 5, |_, _| panic!("unexpected query")), None);
        }
        for op in 1..=5 {
            assert_eq!(write(op, 5, |sql, keys| {
                assert!(sql.contains("attempt_id=? AND disposition='submitting'"));
                assert_eq!(keys, "ma");
                Some(0)
            }), None);
        }
    }

    #[test]
    fn every_transition_has_exact_binds_and_stops_on_an_adapter_failure() {
        for op in (1..=5).chain(8..=13) {
            for charged in [1, 5] {
                assert_eq!(write(op, 5, |sql, keys| {
                    assert_eq!(sql.matches('?').count(), keys.len());
                    assert!(keys.chars().all(|key| "mfuate".contains(key)));
                    Some(if sql.starts_with("SELECT") { charged } else { 1 })
                }), Some(true));
            }
            assert_eq!(write(op, 5, |_, _| None), None);
        }
    }
}
