//! Optional Inbox display projection; no historical payloads are revisited.
use super::{repair, Db};

const SCHEMA: &std::ffi::CStr = c"CREATE TABLE imap_inbox_excerpts(id INTEGER PRIMARY KEY,excerpt TEXT NOT NULL);
    CREATE TRIGGER imap_retire_inbox_excerpt AFTER DELETE ON imap_messages
    BEGIN DELETE FROM imap_inbox_excerpts WHERE id=old.id; END;";

pub(super) fn matches(db: &Db) -> Result<bool, String> {
    Ok(repair::canonical(db, SCHEMA, "imap_inbox_excerpts", b"CREATE TABLE imap_inbox_excerpts(")?
        && repair::canonical(db, SCHEMA, "imap_retire_inbox_excerpt", b"CREATE TRIGGER imap_retire_inbox_excerpt ")?)
}

/// Called only by the verified Inbox ingest owner within its transaction.
/// Keep the existing mirror version: this is a sparse optional projection,
/// not a new wire payload, reader layout or cursor format.
pub(super) fn initialize(db: &Db) -> Result<bool, String> {
    if matches(db)? {
        return Ok(true);
    }
    let q = db.prepare(c"SELECT 1 FROM main.sqlite_master
        WHERE name COLLATE NOCASE IN ('imap_inbox_excerpts','imap_retire_inbox_excerpt') LIMIT 1")?;
    if q.row()? {
        // Leave a foreign or partial optional layout intact. It supplies
        // neither a write target nor a reason to stop ordinary ingestion.
        return Ok(false);
    }
    drop(q);
    db.exec(SCHEMA)?;
    Ok(true)
}
