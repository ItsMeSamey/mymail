//! Cache a date (including a known missing date) without updating the message BLOB.
use super::Db;
use crate::sync::{imap::reconcile::MAX_UIDS, message_date::header_date_ms, sqlite::Stmt};

fn bind_date(q: &Stmt<'_>, index: i32, date: Option<i64>) -> Result<(), String> {
    match date {
        Some(ms) => q.bind_int(index, ms),
        None => q.bind_null(index),
    }
}

/// Must immediately follow the successful imap_messages INSERT on this connection.
pub(super) fn record_insert(db: &Db, date: Option<i64>) -> Result<(), String> {
    let q = db.prepare(c"INSERT INTO imap_dates(id,date_ms) VALUES(last_insert_rowid(),?)")?;
    bind_date(&q, 1, date)?;
    q.row()?;
    Ok(())
}

/// Visit only the current reconciliation cohort in the caller's transaction.
/// An attempted NULL won't be visited again; a concurrently retired row is skipped.
pub(super) fn backfill(db: &Db, ids: &[i64]) -> Result<(), String> {
    if ids.is_empty() {
        return Ok(());
    }
    if ids.len() > MAX_UIDS {
        return Err("Too many cached messages in one date backfill.".into());
    }
    let pending = db.prepare(c"SELECT 1 FROM imap_messages m WHERE m.id=? AND NOT EXISTS(SELECT 1 FROM imap_dates d WHERE d.id=m.id)")?;
    let write = db.prepare(c"INSERT INTO imap_dates(id,date_ms) VALUES(?,?)")?;
    for &id in ids {
        pending.bind_int(1, id)?;
        let missing_date = pending.row()?;
        pending.reset()?;
        if missing_date {
            let prefix = db.blob_prefix(c"imap_messages", c"raw", id, 64 * 1024)?;
            let date = header_date_ms(&prefix);
            write.bind_int(1, id)?;
            bind_date(&write, 2, date)?;
            write.row()?;
            write.reset()?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sync::integration_tests::Fixture;

    #[test]
    fn cached_header_dates_keep_zero_null_and_retired_ids_distinct() {
        let fixture = Fixture::new();
        let file = fixture.0.join("synthetic-dates.sqlite");
        std::fs::File::create(&file).unwrap();
        let db = Db::open(&file).unwrap();
        db.exec(c"CREATE TABLE imap_messages(id INTEGER PRIMARY KEY,raw BLOB NOT NULL);
            CREATE TABLE imap_dates(id INTEGER PRIMARY KEY,date_ms INTEGER);
            CREATE TRIGGER unchanged_payload BEFORE UPDATE ON imap_messages BEGIN SELECT RAISE(FAIL,'payload rewritten'); END;
            BEGIN IMMEDIATE").unwrap();
        let add = db
            .prepare(c"INSERT INTO imap_messages(id,raw) VALUES(?,?)")
            .unwrap();
        let insert = |id: i64, raw: &[u8]| {
            add.bind_int(1, id).unwrap();
            add.bind_blob(2, raw).unwrap();
            add.row().unwrap();
            add.reset().unwrap();
        };
        insert(100, b"Date: Thu, 1 Jan 1970 00:00:00 +0000\r\n\r\nbody");
        insert(
            101,
            b"Subject: No date\r\n\r\nDate: Fri, 2 Jan 1970 00:00:00 +0000",
        );
        insert(102, b"Subject: Imported\r\n\r\n");
        record_insert(&db, Some(-1)).unwrap();
        insert(103, b"Subject: Unknown\r\n\r\n");
        record_insert(&db, None).unwrap();
        // Reject an accidental full-mailbox batch before projecting any dates.
        assert!(backfill(&db, &[100; MAX_UIDS + 1]).is_err());
        backfill(&db, &[100, 101, 102, 103, 104, 100]).unwrap();
        db.exec(c"COMMIT").unwrap();
        let rows = db
            .prepare(c"SELECT id,date_ms,date_ms IS NULL FROM imap_dates ORDER BY id")
            .unwrap();
        for (id, ms, is_null) in [(100, 0, 0), (101, 0, 1), (102, -1, 0), (103, 0, 1)] {
            assert!(rows.row().unwrap());
            assert_eq!(
                (rows.integer(0), rows.integer(1), rows.integer(2)),
                (id, ms, is_null)
            );
        }
        assert!(!rows.row().unwrap());
    }
}
