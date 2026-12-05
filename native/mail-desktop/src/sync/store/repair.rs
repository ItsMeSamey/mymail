//! Advance over metadata IDs, not just missing bodies: a mailbox with no missing
//! bodies must still have a bounded pass.
use super::{maildir::Entry, read, Db};
const ROW_LIMIT: usize = 16;
const READ_LIMIT: usize = 4;
const MAX_BYTES: i64 = 1 << 20;
struct Candidate { id: i64, entry: Option<usize>, count_new: bool }
pub(super) struct Plan { cursor: i64, ceiling: i64, rows: Vec<Candidate> }

/// Capture original fingerprints before the normal merge; changed and newly added
/// files will be projected by the normal sync and must not be read a second time.
pub(super) fn plan(db: &Db, entries: &[Entry]) -> Result<Option<Plan>, String> {
    let q = db.prepare(c"SELECT cursor,ceiling FROM maildir_repair WHERE slot=1")?;
    if !q.row()? { return Ok(None); }
    let cursor = q.integer(0);
    let ceiling = q.integer(1);
    if cursor < 0 || ceiling < cursor { return Err("Invalid Maildir repair progress.".into()); }
    let q = db.prepare(c"SELECT m.id,m.source_key,m.modified,m.nanos,m.bytes,m.flags,b.id IS NULL
        FROM maildir_messages m LEFT JOIN maildir_bodies b ON b.id=m.id
        WHERE m.id>? AND m.id<=? ORDER BY m.id LIMIT ?")?;
    q.bind_int(1, cursor)?;
    q.bind_int(2, ceiling)?;
    q.bind_int(3, ROW_LIMIT as i64)?;
    let mut rows = Vec::with_capacity(ROW_LIMIT);
    while q.row()? {
        let mut candidate = Candidate { id: q.integer(0), entry: None, count_new: false };
        let size = q.integer(4);
        if q.integer(6) != 0 && (0..=MAX_BYTES).contains(&size) {
            let key = q.bytes(1)?;
            if let Ok(i) = entries.binary_search_by(|e| e.key.cmp(&key)) {
                let e = &entries[i];
                // Still-present T-flagged source files are valid body sources,
                // just like a fresh import. Never change their visibility or flags.
                if e.bytes == size as u64
                    && e.modified == q.integer(2) && i64::from(e.modified_nanos) == q.integer(3)
                {
                    candidate.entry = Some(i);
                    candidate.count_new = i64::from(e.flags) == q.integer(5);
                }
            }
        }
        rows.push(candidate);
    }
    Ok(Some(Plan { cursor, ceiling, rows }))
}

#[derive(Debug, Default, PartialEq, Eq)]
pub(super) struct Progress {
    pub(super) updated: usize,
    pub(super) more: bool,
}

pub(super) fn pass(db: &Db, entries: &[Entry], plan: Option<Plan>) -> Result<Progress, String> {
    pass_with(db, entries, plan, read::body)
}

pub(super) fn pass_with(
    db: &Db, entries: &[Entry], plan: Option<Plan>,
    mut project: impl FnMut(&Entry) -> Result<Option<(bool, String)>, String>,
) -> Result<Progress, String> {
    let Some(plan) = plan else { return Ok(Progress::default()); };
    let mut cursor = plan.cursor;
    let mut attempts = 0;
    let mut updated = 0;
    let mut paused = false;
    let mut put = None;
    for row in &plan.rows {
        if let Some(i) = row.entry {
            if attempts == READ_LIMIT {
                paused = true;
                break; // Not attempted: do not advance over this candidate.
            }
            attempts += 1;
            if let Some((html, body)) = project(&entries[i])? {
                let stmt = match put {
                    Some(ref stmt) => stmt,
                    None => put.insert(db.prepare(c"INSERT INTO maildir_bodies(id,body,html) VALUES(?,?,?)")?),
                };
                stmt.bind_int(1, row.id)?;
                stmt.bind_blob(2, body.as_bytes())?;
                stmt.bind_int(3, i64::from(html))?;
                stmt.row()?;
                stmt.reset()?;
                // Flags-only sync may already have counted this ID in the outcome.
                updated += usize::from(row.count_new);
            }
        }
        cursor = row.id;
    }
    // The normal merge may have deleted the old ceiling or a sparse suffix.
    // One primary-key seek after a full window distinguishes real remaining
    // inventory from a numeric gap without scanning it or retrying this pass.
    let more = if paused {
        true
    } else if plan.rows.len() == ROW_LIMIT && cursor < plan.ceiling {
        let next = db.prepare(c"SELECT id FROM maildir_messages
            WHERE id>? AND id<=? ORDER BY id LIMIT 1")?;
        next.bind_int(1, cursor)?;
        next.bind_int(2, plan.ceiling)?;
        next.row()?
    } else {
        false
    };
    if more {
        let set = db.prepare(c"UPDATE maildir_repair SET cursor=? WHERE slot=1")?;
        set.bind_int(1, cursor)?;
        set.row()?;
    } else {
        db.exec(c"DELETE FROM maildir_repair WHERE slot=1")?;
    }
    Ok(Progress { updated, more })
}
