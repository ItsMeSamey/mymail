//! Refresh one finite batch of stored UIDs without changing the server mailbox.
//! Metadata lives apart from the cached wire bodies.
use super::{dates, open_registered, owned, read, scalar, Cursor, Db, Mailbox};
use crate::sync::imap::reconcile::{fetch_flags, FlagsSnapshot, MAX_UIDS};
use std::{
    io::{BufReader, Read, Write},
    path::Path,
};

#[path = "reconcile_feed.rs"]
mod feed;
pub(super) fn owns_author_views(db: &Db) -> Result<bool, String> {
    feed::owns_author_views(db)
}
pub(super) fn advance_view(db: &Db) -> Result<(), String> {
    feed::advance_view(db)
}

const V2:&std::ffi::CStr=c"
    CREATE TABLE imap_sweep(id INTEGER PRIMARY KEY CHECK(id=1), revision INTEGER NOT NULL DEFAULT 0,
        epoch INTEGER NOT NULL DEFAULT 0, after_uid INTEGER NOT NULL DEFAULT 0, ceiling INTEGER NOT NULL DEFAULT 0);
    INSERT INTO imap_sweep(id) VALUES(1);
    CREATE TABLE imap_flag_overrides(id INTEGER PRIMARY KEY, flags INTEGER NOT NULL);
    CREATE TABLE imap_dates(id INTEGER PRIMARY KEY,date_ms INTEGER);
    CREATE INDEX imap_by_date ON imap_dates(date_ms DESC,id DESC);
    CREATE TRIGGER imap_clear_metadata AFTER DELETE ON imap_messages BEGIN
        DELETE FROM imap_flag_overrides WHERE id=old.id;
        DELETE FROM imap_dates WHERE id=old.id;
    END;
    PRAGMA user_version=2;";

pub(super) const RETIRE_AUTHORS: &std::ffi::CStr = c"CREATE TRIGGER imap_remove_mail_authors AFTER DELETE ON imap_messages
        BEGIN DELETE FROM mail_authors WHERE message_id=old.id; END";

pub(super) fn v2_catalog() -> (&'static std::ffi::CStr, &'static std::ffi::CStr) {
    (V2, feed::COMMON)
}

pub(super) fn verify_v1(db: &Db) -> Result<(), String> {
    // initialize_view replaces the old messages view. Verify the original
    // projections while they still exist, before issuing even the v2 DDL.
    const FOREIGN: &str = "Unrecognized v1 IMAP mirror layout.";
    if !owned(db)? || scalar(db, c"PRAGMA user_version")? != 1 { return Err(FOREIGN.into()); }
    for (name, prefix) in [
        ("remote", b"CREATE TABLE remote(".as_slice()), ("imap_messages", b"CREATE TABLE imap_messages("),
        ("imap_epoch_list", b"CREATE INDEX imap_epoch_list "), ("folders", b"CREATE VIEW folders AS "),
        ("messages", b"CREATE VIEW messages AS "), ("message_parts", b"CREATE VIEW message_parts AS "),
    ] {
        if !super::repair::canonical(db, super::SCHEMA, name, prefix)? { return Err(FOREIGN.into()); }
    }
    Ok(())
}

pub(super) fn upgrade_v2(db: &Db) -> Result<(), String> {
    verify_v1(db)?;
    read(db)?;
    db.exec(V2)?;
    feed::initialize_view(db)
}

pub(super) fn upgrade(db: &Db) -> Result<(), String> {
    match scalar(db, c"PRAGMA user_version")? {
        1 => upgrade_v3(db)?,
        2 | 3 => (),
        4 | 5 => return Ok(()),
        _ => return Err("Unsupported desktop IMAP mirror version.".into()),
    }
    super::repair::initialize(db)
}

pub(super) fn upgrade_v3(db: &Db) -> Result<(), String> {
    match scalar(db, c"PRAGMA user_version")? {
        1 => upgrade_v2(db)?,
        2 => (),
        3 => return Ok(()),
        _ => return Err("Unsupported desktop IMAP mirror version.".into()),
    }
    crate::sync::author_store::initialize(db)?;
    // Old display sender strings, cached bodies and unrelated headers cannot
    // establish authors. Only newly admitted message inserts create rows.
    db.exec(RETIRE_AUTHORS)?;
    db.exec(c"PRAGMA user_version=3")
}
#[derive(Default, Debug, PartialEq, Eq)]
pub struct ReconcileReport {
    pub updated: usize,
    pub removed: usize,
    pub more: bool,
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
struct Sweep {
    revision: i64,
    epoch: u32,
    after: u32,
    ceiling: u32,
}
#[derive(Debug, PartialEq, Eq)]
struct Row {
    id: i64,
    uid: u32,
    base: u8,
    effective: u8,
    needs_date: bool,
}
#[derive(Debug, PartialEq, Eq)]
struct Plan {
    migrating: bool,
    version: i64,
    cursor: Cursor,
    sweep: Sweep,
    ceiling: u32,
    rows: Vec<Row>,
    more: bool,
}
const BAD: &str = "Invalid stored IMAP reconciliation state.";
const STALE: &str = "IMAP mirror changed during reconciliation. Retry from the current checkpoint.";
fn uid(value: i64) -> Result<u32, String> {
    u32::try_from(value).map_err(|_| BAD.to_owned())
}

fn select(db: &Db, epoch: u32, after: u32, ceiling: u32, version: i64) -> Result<Vec<Row>, String> {
    let q=db.prepare(if version==1 {
        c"SELECT id,uid,flags,flags,1 FROM imap_messages WHERE epoch=? AND uid>? AND uid<=? ORDER BY uid LIMIT ?"
    }else{
        c"SELECT m.id,m.uid,m.flags,coalesce(o.flags,m.flags),d.id IS NULL FROM imap_messages m
          LEFT JOIN imap_flag_overrides o ON o.id=m.id LEFT JOIN imap_dates d ON d.id=m.id
          WHERE m.epoch=? AND m.uid>? AND m.uid<=? ORDER BY m.uid LIMIT ?"
    })?;
    q.bind_int(1, epoch.into())?;
    q.bind_int(2, after.into())?;
    q.bind_int(3, ceiling.into())?;
    q.bind_int(4, (MAX_UIDS + 1) as i64)?;
    let mut rows = Vec::new();
    while q.row()? {
        rows.push(Row {
            id: q.integer(0),
            uid: uid(q.integer(1))?,
            base: u8::try_from(q.integer(2)).map_err(|_| BAD)?,
            effective: u8::try_from(q.integer(3)).map_err(|_| BAD)?,
            needs_date: q.integer(4) != 0,
        });
    }
    Ok(rows)
}
fn plan(db: &Db, mailbox: &Mailbox) -> Result<Option<Plan>, String> {
    if !owned(db)? {
        return Err("No registered IMAP mirror.".into());
    }
    let (bound, cursor) = read(db)?;
    if &bound != mailbox {
        return Err("The session does not match the registered IMAP mailbox.".into());
    }
    if cursor.active == 0 || cursor.active != cursor.epoch {
        return Ok(None);
    }
    let version = scalar(db, c"PRAGMA user_version")?;
    let sweep = if version == 1 {
        Sweep::default()
    } else {
        let q =
            db.prepare(c"SELECT revision,epoch,after_uid,ceiling FROM imap_sweep WHERE id=1")?;
        if !q.row()? {
            return Err(BAD.into());
        }
        Sweep {
            revision: q.integer(0),
            epoch: uid(q.integer(1))?,
            after: uid(q.integer(2))?,
            ceiling: uid(q.integer(3))?,
        }
    };
    let (after, mut ceiling) = if sweep.epoch == cursor.epoch && sweep.after < sweep.ceiling {
        (sweep.after, sweep.ceiling)
    } else {
        (0, cursor.through)
    };
    let mut rows = select(db, cursor.epoch, after, ceiling, version)?;
    // Local maintenance may remove the tail of a rotation between activations.
    if rows.is_empty() && after != 0 {
        ceiling = cursor.through;
        rows = select(db, cursor.epoch, 0, ceiling, version)?;
    }
    if rows.is_empty() {
        return Ok(None);
    }
    let more = rows.len() > MAX_UIDS;
    if more {
        rows.pop();
    }
    Ok(Some(Plan {
        migrating: version == 1 || feed::still_migrating(db)?,
        version,
        cursor,
        sweep,
        ceiling,
        rows,
        more,
    }))
}
fn snapshot(profile: &Path, target: &super::Registration) -> Result<Option<Plan>, String> {
    let db = open_registered(profile)?.ok_or("No registered IMAP profile.")?;
    db.exec(c"BEGIN")?;
    target.check(&db, profile)?;
    let result = plan(&db, &target.mailbox)?;
    target.check_file(&db, profile)?;
    db.exec(c"COMMIT")?;
    Ok(result)
}

/// At most MAX_UIDS actually stored UIDs. Only a tagged, epoch-matched
/// response can retire a missing requested UID. Nothing else is inferred.
#[cfg(test)]
pub fn reconcile_buffered<S: Read + Write>(
    profile: &Path,
    mailbox: &Mailbox,
    stream: &mut BufReader<S>,
) -> Result<ReconcileReport, String> {
    reconcile_bound(profile, &super::Registration::matching(profile, mailbox)?, stream)
}

pub(in crate::sync) fn reconcile_bound<S: Read + Write>(
    profile: &Path, target: &super::Registration, stream: &mut BufReader<S>,
) -> Result<ReconcileReport, String> {
    let mailbox = &target.mailbox;
    let Some(original) = snapshot(profile, target)? else {
        return Ok(ReconcileReport::default());
    };
    // Serialize flag confirmations even when the later result would be a
    // read-only no-op. A stale response can otherwise beat that observation.
    // The OS releases this guard on process death; no SQLite lock spans I/O.
    let _admission = crate::sync::reconcile_lock::try_acquire(profile, original.cursor.instance)?;
    if snapshot(profile, target)?.as_ref() != Some(&original) {
        return Err(STALE.into());
    }
    let uids: Vec<_> = original.rows.iter().map(|row| row.uid).collect();
    let FlagsSnapshot::Matched(flags) =
        fetch_flags(stream, &mailbox.mailbox, original.cursor.epoch, &uids)
            .map_err(|e| format!("Cannot refresh IMAP flags: {e}"))?
    else {
        return Ok(ReconcileReport::default());
    };
    if flags.windows(2).any(|p| p[0].0 >= p[1].0)
        || flags.iter().any(|(u, _)| uids.binary_search(u).is_err())
    {
        return Err("Unusable IMAP flag snapshot.".into());
    }
    let flag = |uid| {
        flags
            .binary_search_by_key(&uid, |p| p.0)
            .ok()
            .map(|i| flags[i].1)
    };
    let mut report = ReconcileReport {
        more: original.more,
        ..Default::default()
    };
    let mut backfill = Vec::new();
    for row in &original.rows {
        if let Some(value) = flag(row.uid) {
            report.updated += usize::from(value != row.effective);
            if row.needs_date {
                backfill.push(row.id);
            }
        } else {
            report.removed += 1;
        }
    }
    if original.version >= 2
        && !original.migrating
        && original.sweep.epoch == 0
        && !original.more
        && report.updated == 0
        && report.removed == 0
        && backfill.is_empty()
    {
        // Fresh, complete one-cohort confirmations need neither a database
        // write nor an SQLite writer reservation.
        if snapshot(profile, target)?.as_ref() != Some(&original) {
            return Err(STALE.into());
        }
        return Ok(report);
    }
    let db = Db::open(profile)?;
    target.check_file(&db, profile)?;
    if !owned(&db)? {
        return Err(STALE.into());
    }
    db.exec(c"BEGIN IMMEDIATE")?;
    // On any early error the connection closes before returning, rolling back
    // flags, retirements, backfilled dates and the cursor as a unit.
    target.check_file(&db, profile)?;
    if plan(&db, mailbox)?.as_ref() != Some(&original) {
        return Err(STALE.into());
    }
    upgrade(&db)?;
    let remove = db.prepare(c"DELETE FROM imap_messages WHERE id=?")?;
    let custom = db.prepare(c"INSERT OR REPLACE INTO imap_flag_overrides(id,flags) VALUES(?,?)")?;
    let revert = db.prepare(c"DELETE FROM imap_flag_overrides WHERE id=?")?;
    for row in &original.rows {
        let q = match flag(row.uid) {
            None => &remove,
            Some(value) if value == row.effective => continue,
            Some(value) if value == row.base => &revert,
            Some(value) => {
                custom.bind_int(2, value.into())?;
                &custom
            }
        };
        q.bind_int(1, row.id)?;
        q.row()?;
        q.reset()?;
    }
    dates::backfill(&db, &backfill)?;
    feed::advance_view(&db)?;
    let sweep =
        db.prepare(c"UPDATE imap_sweep SET revision=?,epoch=?,after_uid=?,ceiling=? WHERE id=1")?;
    sweep.bind_int(1, original.sweep.revision.checked_add(1).ok_or(BAD)?)?;
    let (epoch, after, ceiling) = if original.more {
        (
            original.cursor.epoch,
            original.rows.last().ok_or(BAD)?.uid,
            original.ceiling,
        )
    } else {
        (0, 0, 0)
    };
    sweep.bind_int(2, epoch.into())?;
    sweep.bind_int(3, after.into())?;
    sweep.bind_int(4, ceiling.into())?;
    sweep.row()?;
    target.check(&db, profile)?;
    db.exec(c"COMMIT")?;
    Ok(report)
}

#[cfg(test)]
#[path = "reconcile_migration_tests.rs"]
mod migration_tests;
#[cfg(test)]
#[path = "reconcile_tests.rs"]
mod tests;
