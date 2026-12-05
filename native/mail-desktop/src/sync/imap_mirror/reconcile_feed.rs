//! Old profiles can lack sort metadata. Preserve their list until a bounded
//! check has covered all pre-upgrade IDs. New IDs receive a date row (possibly
//! NULL) in the same transaction as the message.
use super::Db;

pub(super) const COMMON: &std::ffi::CStr = c"CREATE TABLE imap_feed_upgrade(
    id INTEGER PRIMARY KEY CHECK(id=1), after_id INTEGER NOT NULL, last_id INTEGER NOT NULL);
    CREATE VIEW imap_content AS SELECT m.id AS message_part_id,1 AS folder_id,m.subject,
        (coalesce(o.flags,m.flags) & 8) != 0 AS deleted,0 AS empty,NULL AS encryption_type,
        (coalesce(o.flags,m.flags) & 4) != 0 AS read,(coalesce(o.flags,m.flags) & 32) != 0 AS flagged,
        m.sender AS sender_list FROM imap_messages m LEFT JOIN imap_flag_overrides o ON o.id=m.id
        WHERE m.epoch=(SELECT active FROM remote WHERE id=1);";
const MIXED: &std::ffi::CStr = c"DROP VIEW messages;
    CREATE VIEW messages AS SELECT v.message_part_id AS id,d.date_ms AS date,v.* FROM imap_content v
        LEFT JOIN imap_dates d ON d.id=v.message_part_id;";
const INDEXED: &std::ffi::CStr = c"DROP VIEW messages;
    CREATE VIEW messages AS SELECT d.id,d.date_ms AS date,v.* FROM imap_dates d
        CROSS JOIN imap_content v ON v.message_part_id=d.id;";

pub(super) fn initialize_view(db: &Db) -> Result<(), String> {
    db.exec(COMMON)?;
    // INTEGER PRIMARY KEY maximum: one index endpoint, not a payload scan.
    let last = {
        let q = db.prepare(c"SELECT id FROM imap_messages ORDER BY id DESC LIMIT 1")?;
        if q.row()? {
            q.integer(0)
        } else {
            0
        }
    };
    if last == 0 {
        return db.exec(INDEXED);
    }
    let q = db.prepare(c"INSERT INTO imap_feed_upgrade VALUES(1,0,?)")?;
    q.bind_int(1, last)?;
    q.row()?;
    drop(q);
    db.exec(MIXED)
}

pub(super) fn still_migrating(db: &Db) -> Result<bool, String> {
    db.prepare(c"SELECT 1 FROM imap_feed_upgrade WHERE id=1")?
        .row()
}

// Read inside the caller's pinned folder snapshot. Require the exact local
// message ID, visible folder and active-epoch projections used at creation.
// All three static CREATE VIEW statements below contain no quoted semicolons.
pub(super) fn owns_author_views(db: &Db) -> Result<bool, String> {
    let messages = if still_migrating(db)? { MIXED } else { INDEXED };
    let q = db.prepare(c"SELECT sql FROM main.sqlite_master WHERE type='view'
        AND name IN ('folders','imap_content','messages') ORDER BY name COLLATE BINARY")?;
    for (batch, start) in [
        (super::super::SCHEMA, b"CREATE VIEW folders AS ".as_slice()),
        (COMMON, b"CREATE VIEW imap_content AS ".as_slice()),
        (messages, b"CREATE VIEW messages AS ".as_slice()),
    ] {
        let ddl = batch.to_bytes().split(|&b| b == b';').map(<[u8]>::trim_ascii)
            .find(|sql| sql.starts_with(start)).expect("static mirror view DDL");
        if !q.row()? || !q.key_order(0, ddl)?.is_eq() { return Ok(false); }
    }
    Ok(true)
}

/// Verify at most 32 ID/metadata keys, never reading bodies. Only promote
/// when all still-present legacy IDs have a marker, even if some were retired
/// or their date was genuinely absent. The caller owns a write transaction.
pub(super) fn advance_view(db: &Db) -> Result<(), String> {
    let (after, last) = {
        let s = db.prepare(c"SELECT after_id,last_id FROM imap_feed_upgrade WHERE id=1")?;
        if !s.row()? {
            return Ok(());
        }
        (s.integer(0), s.integer(1))
    };
    let (mut through, mut checked, mut blocked) = (after, 0, false);
    {
        let q = db.prepare(
            c"SELECT m.id,d.id IS NOT NULL FROM imap_messages m
            LEFT JOIN imap_dates d ON d.id=m.id WHERE m.id>? AND m.id<=? ORDER BY m.id LIMIT 32",
        )?;
        q.bind_int(1, after)?;
        q.bind_int(2, last)?;
        while q.row()? {
            if q.integer(1) == 0 {
                blocked = true;
                break;
            }
            through = q.integer(0);
            checked += 1;
        }
    }
    if !blocked && (through == last || checked < 32) {
        db.exec(INDEXED)?;
        return db.exec(c"DELETE FROM imap_feed_upgrade WHERE id=1");
    }
    if through != after {
        let q = db.prepare(c"UPDATE imap_feed_upgrade SET after_id=? WHERE id=1")?;
        q.bind_int(1, through)?;
        q.row()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::super::super::SCHEMA;
    use super::super::V2;
    use super::*;
    use crate::sync::integration_tests::Fixture;

    fn init(f: &Fixture, legacy: bool) -> Db {
        let path = f.0.join("feed.sqlite");
        std::fs::File::create(&path).unwrap();
        let db = Db::open(&path).unwrap();
        db.exec(SCHEMA).unwrap();
        db.exec(c"INSERT INTO remote(id,host,port,account,mailbox,active) VALUES(1,'mail.invalid',993,'a','INBOX',71)").unwrap();
        if legacy {
            db.exec(
                c"WITH RECURSIVE n(i) AS(VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<65)
                INSERT INTO imap_messages(epoch,uid,flags,subject,raw,complete,html)
                SELECT 71,i,0,'subject',x'20',1,0 FROM n",
            )
            .unwrap();
        }
        db.exec(V2).unwrap();
        initialize_view(&db).unwrap();
        db.exec(c"COMMIT").unwrap();
        db
    }
    fn single(db: &Db, sql: &std::ffi::CStr) -> i64 {
        let q = db.prepare(sql).unwrap();
        assert!(q.row().unwrap());
        q.integer(0)
    }
    fn assert_indexed(db: &Db) {
        let q = db
            .prepare(
                c"EXPLAIN QUERY PLAN SELECT m.id,substr(m.subject,1,1024),m.date,
            substr(m.sender_list,1,2048),NULL,NULL,m.read,m.flagged FROM messages m
            WHERE m.folder_id=?1 AND m.deleted=0 AND m.empty=0
            AND EXISTS(SELECT 1 FROM folders WHERE id=?1 AND visible=1)
            ORDER BY m.date DESC,m.id DESC LIMIT 501",
            )
            .unwrap();
        q.bind_int(1, 1).unwrap();
        let mut dates = false;
        while q.row().unwrap() {
            let step = String::from_utf8(q.bytes(3).unwrap()).unwrap();
            dates |= step.contains("imap_by_date");
            assert!(!step.contains("TEMP B-TREE"), "{step}");
        }
        assert!(dates, "date-ordering index was not used");
    }

    #[test]
    fn empty_profile_can_stream_index_immediately() {
        let f = Fixture::new();
        let db = init(&f, false);
        assert!(!still_migrating(&db).unwrap());
        assert_indexed(&db);
    }

    #[test]
    fn all_legacy_mail_remains_visible_during_bounded_promotion() {
        let f = Fixture::new();
        let db = init(&f, true);
        assert!(still_migrating(&db).unwrap());
        assert_eq!(single(&db, c"SELECT count(*) FROM messages"), 65);
        db.exec(
            c"BEGIN IMMEDIATE;
            INSERT INTO imap_dates SELECT id,CASE WHEN id=2 THEN 1710000000000 ELSE NULL END
            FROM imap_messages WHERE id!=3",
        )
        .unwrap();
        advance_view(&db).unwrap();
        assert_eq!(single(&db, c"SELECT after_id FROM imap_feed_upgrade"), 2);
        assert_eq!(
            single(
                &db,
                c"SELECT count(*) FROM messages WHERE id=3 AND date IS NULL"
            ),
            1
        );
        // A genuine missing date and a retired final legacy row need not block promotion.
        db.exec(c"INSERT INTO imap_dates VALUES(3,NULL); DELETE FROM imap_messages WHERE id=65")
            .unwrap();
        advance_view(&db).unwrap();
        assert_eq!(single(&db, c"SELECT after_id FROM imap_feed_upgrade"), 34);
        assert_eq!(single(&db, c"SELECT count(*) FROM messages"), 64);
        advance_view(&db).unwrap();
        db.exec(c"COMMIT").unwrap();
        assert!(!still_migrating(&db).unwrap());
        assert_indexed(&db);
        assert_eq!(single(&db, c"SELECT count(*) FROM messages"), 64);
        assert_eq!(
            single(
                &db,
                c"SELECT id FROM messages ORDER BY date DESC,id DESC LIMIT 1"
            ),
            2
        );
    }
}
