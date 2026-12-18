//! Selected IMAP reader receipts. The host compares its own tags, owns
//! payload identity, and publishes callbacks. This table never sees raw text.
use alloc::vec::Vec;
use super::commands::Error;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Completion { Untagged, Foreign, Accepted, Rejected }

/// The adapters own their comparison (Android command tags are case-insensitive;
/// desktop sync and Android IDLE compare exact tags), and handle a foreign
/// completion differently. A negative matching receipt is never success.
pub fn completion(tagged: bool, matches: bool, accepted: bool) -> Completion {
    use Completion::*;
    match (matches, tagged, accepted) {
        (true, _, true) => Accepted,
        (true, _, false) => Rejected,
        (false, true, _) => Foreign,
        _ => Untagged,
    }
}

fn status(facts: u16) -> u16 {
    let tag = facts & 3;
    match completion(tag != 0, tag == 1, facts & 8 != 0) {
        Completion::Untagged => u16::from(facts & 4 != 0), // 1: report before queuing
        Completion::Accepted => 3,
        Completion::Rejected => 4,
        Completion::Foreign => 2, // ignore, keeping only prior count changes
    }
}
fn retain_after_foreign(facts: u16) -> u16 {
    u16::from(facts == 2)
}
fn idle(facts: u16) -> u16 {
    let matches = facts & 1 != 0;
    match completion(matches, matches, facts & 2 != 0) {
        Completion::Accepted => 4, // OK
        Completion::Rejected => 5, // FAILED
        _ if facts & 4 != 0 => 0, // CONTINUE
        _ if facts & 8 != 0 => 1, // CHANGE
        _ => 7, // ignore
    }
}

// 18 states: tagged and SEARCH counts saturate at two, plus whether the
// most recently seen row is an OK completion. EOF diagnoses completion first.
pub(super) fn strict_search(state: u16, event: u16) -> u16 {
    let (tags, searches) = (state % 3, state / 3 % 3);
    match event {
        0 => tags + searches * 3, // unrelated row
        1 => (tags + 1).min(2) + searches * 3 + 9, // OK completion
        2 => (tags + 1).min(2) + searches * 3, // non-OK completion
        3 => tags + (searches + 1).min(2) * 3,
        _ => {
            if tags != 1 || state < 9 { 0 } // incomplete
            else if searches != 1 { 1 } // missing/ambiguous
            else { 2 } // one candidate, host verifies canonical payload type
        }
    }
}

pub fn table() -> Result<Vec<u16>, Error> {
    let mut out = Vec::new();
    out.try_reserve_exact(42).map_err(|_| Error::Capacity)?;
    out.extend((0..16).map(status));
    out.extend((0..4).map(retain_after_foreign));
    out.extend((0..16).map(idle));
    // Empty/recorded/rejected × missing-or-typed. A second row never proves uniqueness.
    out.extend([2, 1, 2, 2, 2, 2]);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn receipt_table_preserves_tag_priority_and_callbacks() {
        let table = table().unwrap();
        assert_eq!(table.len(), 42);
        assert_eq!(&table[36..42], &[2, 1, 2, 2, 2, 2]);
        assert_eq!(&table[0..16], &[0, 4, 2, 2, 1, 4, 2, 2, 0, 3, 2, 2, 1, 3, 2, 2]);
        assert_eq!(&table[16..20], &[0, 0, 1, 0]);
        assert_eq!(&table[20..36], &[7, 5, 7, 4, 0, 5, 0, 4, 1, 5, 1, 4, 0, 5, 0, 4]);
    }

    #[test]
    fn definitive_search_needs_one_search_and_one_last_positive_completion() {
        let run = |events: &[u16]| strict_search(events.iter().fold(0, |s, &event| strict_search(s, event)), 4);
        assert_eq!(run(&[0, 3, 0, 1]), 2);
        assert_eq!(run(&[3, 3, 1]), 1);
        assert_eq!(run(&[0, 1]), 1);
        assert_eq!(run(&[3, 2]), 0);
        assert_eq!(run(&[3, 1, 0]), 0);
        assert_eq!(run(&[1, 3, 1]), 0);
        assert_eq!(run(&[3, 2, 1]), 0);
        assert_eq!(run(&[0, 3, 3, 0]), 0);
    }
}
