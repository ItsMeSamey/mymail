//! Ordered durable queue orchestration. A returned effect is permission for
//! exactly one host operation; this module never opens a provider or storage.
//! All enum ordinals below are the V1 wire contract with the Android adapter.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Action {
    Block, Skip, Report, Append, Replace, MarkAll, Flag, Delete, Expunge,
    Transfer, TransferRead, EmptySpam, EmptyTrash,
}

pub fn action(name: &str) -> Action {
    use Action::*;
    match name {
        "append" => Append,
        "replace" => Replace,
        "mark_all_as_read" => MarkAll,
        "set_flag" => Flag,
        "delete" => Delete,
        "expunge" => Expunge,
        "move_or_copy" => Transfer,
        "move_and_mark_as_read" => TransferRead,
        "empty_spam" => EmptySpam,
        "empty_trash" => EmptyTrash,
        _ => Block,
    }
}

pub fn begin(name: &str, mutation: bool, held: bool, affected: bool, reported: bool) -> Action {
    use Action::*;
    let op = action(name);
    let bound = matches!(op, MarkAll | Flag | Delete | Expunge | Transfer | TransferRead);
    if op == Block || mutation != bound || (held && !bound) { return Block; }
    if !held { return op; }
    if affected && !reported { Report } else { Skip }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Settlement { Stop, Retire, Reload, Hold, WrapAndStop, UnexpectedDrop }

/// A replacement can rewrite later rows. Never execute a stale snapshot.
/// A transient failure stops the entire pass. A held mutation stays in its
/// original slot with all UID evidence, but does not block unrelated rows.
pub fn settle(mutation: bool, event: i32) -> Settlement {
    use Settlement::*;
    match (event, mutation) {
        (0, _) => Retire,
        (1, false) => Reload,
        (2 | 3, true) => Hold,
        (3, false) => Retire,
        (5, true) => WrapAndStop,
        (5, false) => UnexpectedDrop,
        _ => Stop,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Append { Stop, ProbeMessageId, Upload, AdoptUid, Refetch }

pub fn append(stage: i32, observed: bool) -> Append {
    use Append::*;
    match (stage, observed) {
        (0, true) => ProbeMessageId,
        (0 | 1, false) => Upload,
        (1 | 2, true) => AdoptUid,
        (2, false) => Refetch,
        _ => Stop,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Remote { None, CheckUpload, CheckTrash, Append, Delete, Move, MoveRead, Seen }

/// An Outbox row has no remote source. Resolve that case before evaluating
/// local-only folder rules. Capability observation is lazy and never a fallback
/// to permanent deletion for an unknown policy or missing capability result.
pub fn after_delete(outbox: bool, local: bool, synced: bool, immediate: bool,
                    policy: i32, mark_read: bool, capability: i32) -> Remote {
    use Remote::*;
    if outbox {
        return match (immediate, capability) {
            (false, -1) => CheckUpload,
            (false, 1) => Append,
            _ => None,
        };
    }
    if local || !synced { return None; }
    match (policy, immediate, capability) {
        (1, true, _) | (1, false, 0) => Delete,
        (1, false, -1) => CheckTrash,
        (1, false, 1) if mark_read => MoveRead,
        (1, false, 1) => Move,
        (2, _, _) => Seen,
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn held_or_malformed_rows_never_issue_effects() {
        for name in ["set_flag", "delete", "expunge", "mark_all_as_read", "move_or_copy", "move_and_mark_as_read"] {
            assert_eq!(begin(name, true, true, true, false), Action::Report);
            assert_eq!(begin(name, true, true, true, true), Action::Skip);
            assert_eq!(begin(name, true, true, false, false), Action::Skip);
            assert_eq!(begin(name, false, false, false, false), Action::Block);
        }
        assert_eq!(begin("unknown", false, false, false, false), Action::Block);
        assert_eq!(settle(true, 3), Settlement::Hold);
        assert_eq!(settle(false, 3), Settlement::Retire);
        assert_eq!(settle(false, 1), Settlement::Reload);
        for mutation in [false, true] {
            assert_eq!(settle(mutation, 4), Settlement::Stop);
            assert_eq!(settle(mutation, 99), Settlement::Stop);
        }
    }

    #[test]
    fn no_second_upload_after_remote_evidence() {
        assert_eq!(append(0, true), Append::ProbeMessageId);
        assert_eq!(append(1, true), Append::AdoptUid);
        assert_eq!(append(2, false), Append::Refetch);
    }

    #[test]
    fn local_deletions_and_remote_capabilities() {
        use Remote::*;
        assert_eq!(after_delete(true, true, false, false, 0, false, -1), CheckUpload);
        assert_eq!(after_delete(true, true, false, false, 0, false, 1), Append);
        assert_eq!(after_delete(true, false, true, true, 1, false, 1), None);
        assert_eq!(after_delete(false, true, true, true, 1, false, 1), None);
        assert_eq!(after_delete(false, false, false, true, 1, false, 1), None);
        assert_eq!(after_delete(false, false, true, false, 1, true, -1), CheckTrash);
        assert_eq!(after_delete(false, false, true, false, 1, true, 1), MoveRead);
        assert_eq!(after_delete(false, false, true, false, 1, false, 1), Move);
        assert_eq!(after_delete(false, false, true, false, 1, false, 0), Delete);
        assert_eq!(after_delete(false, false, true, true, 2, true, -1), Seen);
        assert_eq!(after_delete(false, false, true, true, 9, false, 0), None);
    }
}
