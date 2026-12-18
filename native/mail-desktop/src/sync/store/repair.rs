//! Advance over metadata IDs, not just missing bodies: a mailbox with no missing
//! bodies must still have a bounded pass.
use super::{maildir, maildir::Entry, read, Db, ManualMaildirTarget, Refresh};
use std::path::Path;
const ROW_LIMIT: usize = 16;
const READ_LIMIT: usize = 4;
const MAX_BYTES: i64 = 1 << 20;
#[derive(PartialEq, Eq)]
pub(super) struct Stamp { key: Vec<u8>, modified: i64, nanos: i64, bytes: i64, flags: i64 }

// The direct primary-key lookup also tests exhaustion *before* the ordinary
// repair pass. Finishing the last range cannot admit an extra read this pass.
pub(super) fn missing_stamp(db: &Db, id: i64) -> Result<Option<Stamp>, String> {
    let q = db.prepare(c"SELECT source_key,modified,nanos,bytes,flags FROM maildir_messages m
        WHERE id=? AND typeof(source_key)='blob' AND length(source_key) BETWEEN 1 AND 4096
        AND typeof(modified)='integer' AND typeof(nanos)='integer' AND nanos BETWEEN 0 AND 999999999
        AND typeof(bytes)='integer' AND bytes BETWEEN 0 AND ?
        AND typeof(flags)='integer' AND flags BETWEEN 0 AND ? AND (flags & ?)=0
        AND NOT EXISTS(SELECT 1 FROM maildir_repair WHERE slot=1)
        AND NOT EXISTS(SELECT 1 FROM maildir_bodies WHERE id=m.id)")?;
    q.bind_int(1, id)?;
    q.bind_int(2, MAX_BYTES)?;
    q.bind_int(3, i64::from(crate::sync::MESSAGE_FLAG_MASK))?;
    q.bind_int(4, i64::from(maildir::TRASHED))?;
    if !q.row()? { return Ok(None); }
    Ok(Some(Stamp { key: q.bytes(0)?, modified: q.integer(1), nanos: q.integer(2),
        bytes: q.integer(3), flags: q.integer(4) }))
}

pub(super) fn selected_entry<'e>(db: &Db, profile: &Path, t: &ManualMaildirTarget,
    entries: &'e [Entry]) -> Option<&'e Entry> {
    if !db.matches_selected_file(&t.profile_file, profile)
        || missing_stamp(db, t.id).ok().flatten().as_ref() != Some(&t.stamp) { return None; }
    let s = &t.stamp;
    let e = &entries[entries.binary_search_by(|e| e.key().cmp(&s.key)).ok()?];
    (e.modified == s.modified && i64::from(e.modified_nanos) == s.nanos
        && e.bytes == s.bytes as u64 && i64::from(e.flags) == s.flags).then_some(e)
}

pub(super) fn selected_body(db: &Db, profile: &Path, t: &ManualMaildirTarget, entry: &Entry, dated: bool) -> Result<bool, String> {
    // The transaction excluded ordinary changed rows and slot-1 candidates.
    // Missing bodies are ineligible for slots 2/3. Never populate a reply,
    // author, CID, flag or attachment projection on behalf of this one-row read.
    let body = match read::historical(entry, read::RepairSource::MissingBody) {
        Ok(read::Historical::Verified(m, _)) => m.text.map(|s| (false, s)).or_else(|| m.html.map(|s| (true, s))),
        Ok(read::Historical::BodyOnly(html, s)) => Some((html, s)),
        _ => None, // Offline or changed during the optional read: keep normal sync results.
    };
    let Some((html, body)) = body else { return Ok(false); };
    if !db.matches_selected_file(&t.profile_file, profile) { return Ok(false); }
    put_body(db, t.id, html, &body, dated)?;
    Ok(true)
}

struct Candidate { id: i64, entry: Option<usize>, count_new: bool }
pub(super) struct Plan { refresh: Refresh, slot: i64, cursor: i64, ceiling: i64, rows: Vec<Candidate> }

/// Capture original fingerprints before the normal merge; changed and newly added
/// files will be projected by the normal sync and must not be read a second time.
pub(super) fn plan(db: &Db, entries: &[Entry], refresh: Refresh) -> Result<Option<Plan>, String> {
    let q = db.prepare(c"SELECT cursor,ceiling,slot FROM maildir_repair
        WHERE slot<>3 OR ? ORDER BY slot=3 DESC,slot LIMIT 1")?;
    q.bind_int(1, i64::from(refresh == Refresh::Manual))?;
    if !q.row()? { return Ok(None); }
    let cursor = q.integer(0);
    let ceiling = q.integer(1);
    let slot = q.integer(2);
    if !(1..=3).contains(&slot) || cursor < 0 || ceiling < cursor { return Err("Invalid Maildir repair progress.".into()); }
    let q = db.prepare(c"SELECT m.id,m.source_key,m.modified,m.nanos,m.bytes,m.flags,b.id IS NULL,r.id IS NULL,r.address IS NULL
        FROM maildir_messages m LEFT JOIN maildir_bodies b ON b.id=m.id
        LEFT JOIN maildir_reply r ON r.id=m.id
        WHERE m.id>? AND m.id<=? ORDER BY m.id LIMIT ?")?;
    q.bind_int(1, cursor)?;
    q.bind_int(2, ceiling)?;
    q.bind_int(3, ROW_LIMIT as i64)?;
    let mut rows = Vec::with_capacity(ROW_LIMIT);
    while q.row()? {
        let mut candidate = Candidate { id: q.integer(0), entry: None, count_new: false };
        let size = q.integer(4);
        let missing_body = q.integer(6) != 0;
        let missing_reply = q.integer(7) != 0;
        let eligible = match slot {
            1 => missing_body,
            2 => !missing_body && missing_reply,
            _ => !missing_body && !missing_reply && q.integer(8) != 0,
        };
        if eligible && (0..=MAX_BYTES).contains(&size) {
            let key = q.bytes(1)?;
            if let Ok(i) = entries.binary_search_by(|e| e.key().cmp(&key)) {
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
    Ok(Some(Plan { refresh, slot, cursor, ceiling, rows }))
}

#[derive(Debug, Default, PartialEq, Eq)]
pub(super) struct Progress {
    pub(super) updated: usize,
    pub(super) more: bool,
}

pub(super) fn pass(db: &Db, entries: &[Entry], plan: Option<Plan>, dated: bool) -> Result<Progress, String> {
    let Some(plan) = plan else { return Ok(Progress::default()); };
    let slot = plan.slot;
    let source = match slot {
        1 => read::RepairSource::MissingBody,
        2 => read::RepairSource::MissingReply,
        _ => read::RepairSource::Announcement,
    };
    walk(db, entries, Some(plan), |id, entry| {
        let (message, reply) = match read::historical(entry, source)? {
            read::Historical::Verified(message, reply) => (message, reply),
            read::Historical::BodyOnly(html, body) => {
                // An independently readable MIME body is not envelope evidence.
                put_body(db, id, html, &body, dated)?;
                return Ok(true);
            }
            read::Historical::Unavailable => return Ok(false),
        };
        let Some((html, body)) = message.text.as_ref().map(|s| (false, s))
            .or_else(|| message.html.as_ref().map(|s| (true, s)))
        else { return Ok(false); };
        if slot == 1 { put_body(db, id, html, body, dated)?; }
        let installed = verified_reply(db, id, &message, html, body, reply.as_deref(), slot == 3)?;
        Ok(slot == 1 || installed)
    })
}

#[cfg(test)]
pub(super) fn pass_with(
    db: &Db, entries: &[Entry], plan: Option<Plan>,
    mut project: impl FnMut(&Entry) -> Result<Option<(bool, String)>, String>,
) -> Result<Progress, String> {
    if plan.as_ref().is_some_and(|p| p.slot != 1) {
        return Err("Expected a body repair checkpoint.".into());
    }
    let dated = super::schema::version(db)? >= 11;
    walk(db, entries, plan, |id, entry| {
        if let Some((html, body)) = project(entry)? {
            put_body(db, id, html, &body, dated)?;
            Ok(true)
        } else { Ok(false) }
    })
}

fn put_body(db: &Db, id: i64, html: bool, body: &str, dated: bool) -> Result<(), String> {
    let q = db.prepare(c"INSERT INTO maildir_bodies(id,body,html) VALUES(?,?,?)")?;
    q.bind_int(1, id)?;
    q.bind_blob(2, body.as_bytes())?;
    q.bind_int(3, i64::from(html))?;
    q.row()?;
    // A recovered display projection cannot vouch for the original instant,
    // even when an externally lost body is replaced under the same file stamp.
    if dated {
        let clear = db.prepare(c"UPDATE maildir_reply SET sent_ms=NULL WHERE id=? AND sent_ms IS NOT NULL")?;
        clear.bind_int(1, id)?;
        clear.row()?;
    }
    Ok(())
}

fn walk(
    db: &Db, entries: &[Entry], plan: Option<Plan>,
    mut project: impl FnMut(i64, &Entry) -> Result<bool, String>,
) -> Result<Progress, String> {
    let Some(plan) = plan else { return Ok(Progress::default()); };
    let mut cursor = plan.cursor;
    let mut attempts = 0;
    let mut updated = 0;
    let mut paused = false;
    for row in &plan.rows {
        if let Some(i) = row.entry {
            if attempts == READ_LIMIT {
                paused = true;
                break; // Not attempted: do not advance over this candidate.
            }
            attempts += 1;
            if project(row.id, &entries[i])? {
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
        let set = db.prepare(c"UPDATE maildir_repair SET cursor=? WHERE slot=?")?;
        set.bind_int(1, cursor)?;
        set.bind_int(2, plan.slot)?;
        set.row()?;
    } else {
        let clear = db.prepare(c"DELETE FROM maildir_repair WHERE slot=?")?;
        clear.bind_int(1, plan.slot)?;
        clear.row()?;
    }
    let mut more = more;
    if !more {
        // Discard only empty ranges. Each remaining checkpoint costs one indexed seek.
        let manual = i64::from(plan.refresh == Refresh::Manual);
        let clear = db.prepare(c"DELETE FROM maildir_repair WHERE (slot<>3 OR ?)
            AND NOT EXISTS(SELECT 1 FROM maildir_messages m WHERE m.id>maildir_repair.cursor AND m.id<=maildir_repair.ceiling)")?;
        clear.bind_int(1, manual)?;
        clear.row()?;
        let next = db.prepare(c"SELECT 1 FROM maildir_repair WHERE slot<>3 OR ? LIMIT 1")?;
        next.bind_int(1, manual)?;
        more = next.row()?;
    }
    Ok(Progress { updated, more })
}

// A key, size and timestamp alone do not identify the displayed content. Match
// the complete visible projection before attaching a historical reply address.
fn verified_reply(db: &Db, id: i64, message: &super::message::Parsed, html: bool,
    body: &str, reply: Option<&str>, announcement: bool) -> Result<bool, String> {
    if announcement {
        let Some(address) = reply else { return Ok(false) };
        // A changed hidden header cannot redirect an old negative. Only the sole
        // originally indexed From mailbox may receive an announcement reply.
        let q = db.prepare(c"SELECT 1 FROM mail_authors WHERE message_id=?1 AND position=0 AND address=?2 COLLATE BINARY
            AND NOT EXISTS(SELECT 1 FROM mail_authors WHERE message_id=?1 AND position<>0)")?;
        q.bind_int(1, id)?;
        q.bind_text(2, address)?;
        if !q.row()? { return Ok(false); }
    }
    {
        let q = db.prepare(c"SELECT b.body FROM maildir_messages m JOIN maildir_bodies b ON b.id=m.id
            LEFT JOIN maildir_reply r ON r.id=m.id
            WHERE m.id=? AND typeof(m.subject)='text' AND m.subject=? COLLATE BINARY
            AND (m.sender IS NULL OR typeof(m.sender)='text') AND m.sender IS ? COLLATE BINARY
            AND b.html=? AND typeof(b.body)='blob' AND length(b.body)=?
            AND r.address IS NULL AND (r.id IS NOT NULL)=?")?;
        q.bind_int(1, id)?;
        q.bind_text(2, &message.subject)?;
        if let Some(sender) = message.sender.as_deref() { q.bind_text(3, sender)?; }
        else { q.bind_null(3)?; }
        q.bind_int(4, i64::from(html))?;
        q.bind_int(5, i64::try_from(body.len()).map_err(|_| "Maildir body too large.")?)?;
        q.bind_int(6, i64::from(announcement))?;
        if !q.row()? || !q.key_order(0, body.as_bytes())?.is_eq() { return Ok(false); }
    }
    let q = db.prepare(if announcement { c"UPDATE maildir_reply SET address=?2 WHERE id=?1 AND address IS NULL" }
        else { c"INSERT INTO maildir_reply(id,address) VALUES(?,?)" })?;
    q.bind_int(1, id)?;
    if let Some(addr) = reply { q.bind_text(2, addr)?; } else { q.bind_null(2)?; }
    q.row()?;
    Ok(reply.is_some())
}
