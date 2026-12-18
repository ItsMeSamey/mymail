//! Account-local composer journal. The caller supplies an already locked
//! database and retains all account, file, platform and delivery effects.
#[derive(Clone, Copy)]
#[repr(i32)]
pub enum Sql {
    Find, DoneByDraft, DoneBySession, DoneByEither, Unresolved, DraftProof,
    InsertBlank, InsertDraft, Retire, Release, Acknowledge, Unchanged, Finish, RecordDraft,
}

pub fn statement(op: i32) -> Option<&'static core::ffi::CStr> {
    Some(match op {
        op if op == Sql::Find as i32 => c"SELECT action_id, session_id, draft_id, state FROM compose_actions WHERE action_id = ? ORDER BY rowid",
        op if op == Sql::DoneByDraft as i32 => c"SELECT action_id, session_id, draft_id, state FROM compose_actions WHERE state = 'done' AND (draft_id = ?) ORDER BY rowid",
        op if op == Sql::DoneBySession as i32 => c"SELECT action_id, session_id, draft_id, state FROM compose_actions WHERE state = 'done' AND (session_id = ?) ORDER BY rowid",
        op if op == Sql::DoneByEither as i32 => c"SELECT action_id, session_id, draft_id, state FROM compose_actions WHERE state = 'done' AND (draft_id = ? OR session_id = ?) ORDER BY rowid",
        op if op == Sql::Unresolved as i32 => c"SELECT action_id, session_id, draft_id, state FROM compose_actions WHERE state IN ('prepared','queued') ORDER BY rowid",
        op if op == Sql::DraftProof as i32 => c"SELECT message_part_id, folder_id FROM messages WHERE id = ? AND empty = 0 AND deleted = 0",
        op if op == Sql::InsertBlank as i32 => c"INSERT INTO compose_actions (action_id, session_id, draft_id, state) VALUES (?, ?, NULL, 'prepared')",
        op if op == Sql::InsertDraft as i32 => c"INSERT INTO compose_actions (action_id, session_id, draft_id, state, draft_part, draft_folder, draft_revision) VALUES (?, ?, ?, 'prepared', ?, ?, ?)",
        op if op == Sql::Retire as i32 => c"UPDATE compose_actions SET state = 'retired' WHERE action_id = ? AND state = 'prepared'",
        op if op == Sql::Release as i32 => c"UPDATE compose_actions SET state = 'released' WHERE action_id = ? AND state = 'done'",
        op if op == Sql::Acknowledge as i32 => c"UPDATE compose_actions SET state = 'queued', queued_message_id = ? WHERE action_id = ? AND state = 'prepared'",
        op if op == Sql::Unchanged as i32 => c"SELECT m.folder_id, m.uid FROM compose_actions a JOIN messages m ON m.id = a.draft_id \
            AND m.message_part_id = a.draft_part AND m.folder_id = a.draft_folder \
            JOIN compose_draft_revision g ON g.draft_id = a.draft_id AND g.revision = a.draft_revision \
            WHERE a.action_id = ? AND a.state = 'queued' AND m.empty = 0 AND m.deleted = 0",
        op if op == Sql::Finish as i32 => c"UPDATE compose_actions SET state = 'done' WHERE action_id = ? AND state = 'queued'",
        op if op == Sql::RecordDraft as i32 => c"INSERT OR REPLACE INTO compose_draft_revision(draft_id,root,revision) SELECT id,message_part_id,? FROM messages WHERE id = ?",
        _ => return None,
    })
}

/// Derive the host's receipt/admission bits from the exact stored UTF-16 word.
pub fn phase(word: &[u16]) -> i32 {
    let same = |value: &str| word.iter().copied().eq(value.bytes().map(u16::from));
    if same("prepared") { 1 }
    else if same("queued") { 2 }
    else if same("done") || same("released") { 2 | 4 }
    else { 0 }
}

pub const fn reentry(action: bool, session: bool, draft: bool, orphan: bool) -> i32 {
    if action || session || draft { 1 }
    else if orphan { 2 } // host must separately verify the record is not live
    else { 0 }
}

/// Cache all four Boolean inputs into sixteen 2-bit answers. No scan-time
/// crossing or receipt payload copy is needed for Android row iteration.
pub const fn reentry_table() -> u32 {
    let mut n = 0;
    let mut table = 0;
    while n < 16 {
        let result = reentry(n & 1 != 0, n & 2 != 0, n & 4 != 0, n & 8 != 0);
        table |= (result as u32) << (n * 2);
        n += 1;
    }
    table
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Step { Find, SameSource, ActiveConflict, DoneConflict, DraftProof, Insert, Busy }

pub enum Reply<A> { Row(Option<A>), Yes(bool) }
#[derive(Debug, PartialEq, Eq)]
pub enum Error { Bridge, DifferentSource, Busy, MissingDraft }

/// An existing receipt wins over scan/proof, but only for the same exact
/// session/draft. New reservations must prove a live draft at insertion time.
pub fn prepare<A>(
    has_draft: bool, mut host: impl FnMut(Step) -> Option<Reply<A>>,
) -> Result<A, Error> {
    fn check<A>(reply: Option<Reply<A>>) -> Result<bool, Error> {
        match reply { Some(Reply::Yes(value)) => Ok(value), _ => Err(Error::Bridge) }
    }
    match host(Step::Find) {
        Some(Reply::Row(Some(row))) => {
            return if check(host(Step::SameSource))? { Ok(row) } else { Err(Error::DifferentSource) };
        }
        Some(Reply::Row(None)) => {}
        _ => return Err(Error::Bridge),
    }
    if check(host(Step::ActiveConflict))? || check(host(Step::DoneConflict))? {
        return Err(Error::Busy);
    }
    if has_draft && !check(host(Step::DraftProof))? {
        return Err(Error::MissingDraft);
    }
    match host(Step::Insert) { Some(Reply::Row(Some(row))) => Ok(row), _ => Err(Error::Bridge) }
}

#[test]
fn prepare_has_no_effect_after_wrong_owner_conflict_or_missing_revision() {
    use alloc::vec::Vec;
    use Step::*;
    let log = |answers: &[Reply<i64>], draft: bool| {
        let mut trace = Vec::new();
        let mut answers = answers.iter().map(|r| match r {
            Reply::Yes(value) => Reply::Yes(*value), Reply::Row(value) => Reply::Row(*value),
        });
        let result = prepare(draft, |step| { trace.push(step); answers.next() });
        (trace, result)
    };
    use Reply::{Row, Yes};
    assert_eq!(log(&[Row(Some(-2)), Yes(true)], true), (alloc::vec![Find, SameSource], Ok(-2)));
    assert_eq!(log(&[Row(Some(0)), Yes(false)], false), (alloc::vec![Find, SameSource], Err(Error::DifferentSource)));
    assert_eq!(log(&[Row(None), Yes(true)], true), (alloc::vec![Find, ActiveConflict], Err(Error::Busy)));
    assert_eq!(log(&[Row(None), Yes(false), Yes(true)], true),
        (alloc::vec![Find, ActiveConflict, DoneConflict], Err(Error::Busy)));
    assert_eq!(log(&[Row(None), Yes(false), Yes(false), Yes(false)], true),
        (alloc::vec![Find, ActiveConflict, DoneConflict, DraftProof], Err(Error::MissingDraft)));
    assert_eq!(log(&[Row(None), Yes(false), Yes(false), Yes(true), Row(Some(i64::MIN))], true),
        (alloc::vec![Find, ActiveConflict, DoneConflict, DraftProof, Insert], Ok(i64::MIN)));
    assert_eq!(log(&[Row(None), Yes(false), Yes(false), Row(Some(i64::MAX))], false),
        (alloc::vec![Find, ActiveConflict, DoneConflict, Insert], Ok(i64::MAX)));
    assert_eq!(log(&[Row(None), Yes(false)], false),
        (alloc::vec![Find, ActiveConflict, DoneConflict], Err(Error::Bridge)));
}

#[test]
fn phase_and_reentry_preserve_independent_ownership_guards() {
    for (text, expected) in [("prepared", 1), ("queued", 2), ("done", 6), ("released", 6),
        ("retired", 0), ("PREPARED", 0), ("queued\0", 0), ("", 0)] {
        assert_eq!(phase(&text.encode_utf16().collect::<alloc::vec::Vec<_>>()), expected);
    }
    assert_eq!(reentry(false, false, false, false), 0);
    assert_eq!(reentry(false, false, false, true), 2);
    for (action, session, draft) in [(true, false, false), (false, true, false), (false, false, true)] {
        assert_eq!(reentry(action, session, draft, true), 1);
    }
    for key in 0..16 {
        assert_eq!(((reentry_table() >> (key * 2)) & 3) as i32,
            reentry(key & 1 != 0, key & 2 != 0, key & 4 != 0, key & 8 != 0));
    }
    let proof = statement(Sql::Unchanged as i32).unwrap().to_str().unwrap();
    for required in ["m.message_part_id = a.draft_part", "m.folder_id = a.draft_folder",
        "g.revision = a.draft_revision", "a.state = 'queued'", "m.empty = 0", "m.deleted = 0"] {
        assert!(proof.contains(required));
    }
    assert!(statement(-1).is_none());
}
