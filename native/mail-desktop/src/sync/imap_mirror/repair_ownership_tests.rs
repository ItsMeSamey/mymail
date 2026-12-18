use super::{initialize, repair_cached};
use super::super::{reconcile, scalar, Db, Mailbox, SCHEMA};
use crate::{store::Store, sync::integration_tests::Fixture};
use std::{ffi::CStr, fs, path::Path};

const RAW: [&[u8]; 2] = [
    b"From: Literal <source@example.invalid>\r\nSubject: Cached fixture\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nFirst body.",
    b"From: Literal <source@example.invalid>\r\nSubject: Cached fixture\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=part\r\n\r\n--part\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nSecond body.\r\n--part--\r\n",
];

fn legacy(profile: &Path) -> Mailbox {
    legacy_at(profile, 3)
}

fn legacy_at(profile: &Path, version: u8) -> Mailbox {
    assert!(Db::publish_new(profile, |db| {
        db.exec(SCHEMA)?;
        db.exec(c"INSERT INTO remote(id,host,port,account,mailbox,active,epoch,through_uid)
            VALUES(1,'example.invalid',993,'synthetic','INBOX',5,5,12)")?;
        let q = db.prepare(c"INSERT INTO imap_messages(id,uid,epoch,subject,sender,raw,complete,html,flags)
                             VALUES(?1,?1,5,'Cached fixture','Legacy display text',?2,1,0,0)")?;
        for (offset, raw) in RAW.into_iter().enumerate() {
            q.bind_int(1, 11 + offset as i64)?;
            q.bind_blob(2, raw)?;
            q.row()?;
            q.reset()?;
        }
        drop(q);
        if version == 2 {
            reconcile::upgrade_v2(db)?;
            db.exec(c"INSERT INTO imap_dates(id,date_ms) VALUES(11,1700000000011),(12,1700000000012);
                INSERT INTO imap_flag_overrides(id,flags) VALUES(11,4),(12,32)")?;
            reconcile::advance_view(db)?;
        } else {
            reconcile::upgrade_v3(db)?;
        }
        db.exec(c"COMMIT")
    }).unwrap());
    Mailbox {
        host: "example.invalid".into(), port: 993,
        account: "synthetic".into(), mailbox: "INBOX".into(),
    }
}

#[test]
fn matching_version_is_not_permission_to_repair_another_profile() {
    let tmp = Fixture::new();
    let altered_feed = c"DROP VIEW messages;
        CREATE VIEW messages AS SELECT v.message_part_id AS id,d.date_ms AS date,v.* FROM imap_content v
        LEFT JOIN imap_dates d ON d.id=v.message_part_id WHERE v.subject != 'not this feed'";
    let altered_authors = c"DROP TABLE mail_authors;
        CREATE TABLE mail_authors(message_id INTEGER,position INTEGER,address TEXT,label TEXT)";
    for (case, change) in [
        ("different-feed", Some(altered_feed)), ("invalid-authors", Some(altered_authors)),
        ("wrong-binding", None::<&CStr>),
    ] {
        let profile = tmp.0.join(case);
        let mut mailbox = legacy(&profile);
        if let Some(sql) = change {
            Db::open(&profile).unwrap().exec(sql).unwrap();
        } else {
            mailbox.account = "other-account".into();
        }
        let before = fs::read(&profile).unwrap();
        assert!(repair_cached(&profile, &mailbox).is_err(), "{case} must refuse repair");
        assert_eq!(fs::read(&profile).unwrap(), before, "{case} modified the profile");
        let db = Db::open_readonly(&profile).unwrap();
        assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 3);
        assert_eq!(scalar(&db, c"SELECT count(*) FROM sqlite_master
            WHERE name IN ('imap_body_repair','imap_repaired_bodies')").unwrap(), 0);
    }
}

#[test]
fn late_overlay_write_failure_rolls_back_both_projection_and_cursor_then_retries() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("cache.sqlite");
    let mailbox = legacy(&profile);
    let db = Db::open(&profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    initialize(&db).unwrap();
    db.exec(c"COMMIT").unwrap();
    assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 4);
    let cursor = || {
        let q = db.prepare(c"SELECT after_id,ceiling FROM imap_body_repair WHERE id=1").unwrap();
        assert!(q.row().unwrap());
        (q.integer(0), q.integer(1))
    };
    let before = cursor();
    db.exec(c"CREATE TRIGGER fail_second_cached_projection BEFORE INSERT ON imap_repaired_bodies
            WHEN NEW.id=12 BEGIN SELECT RAISE(ABORT,'synthetic cache write failure'); END").unwrap();
    let failure = repair_cached(&profile, &mailbox).err().expect("second overlay insert must fail");
    assert!(failure.contains("SQLite"), "expected a write failure rather than refused setup: {failure}");
    assert_eq!(cursor(), before);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_repaired_bodies").unwrap(), 0);
    let reader = Store::open(&profile).unwrap();
    // Explicit opens can still use complete originals. They must not finish
    // a failed repair, publish an overlay, or consume its writer checkpoint.
    assert_eq!(reader.read_scene(1, 11).unwrap().text, "First body.");
    assert_eq!(reader.read_scene(1, 12).unwrap().text, "Second body.");
    assert_eq!(cursor(), before);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_repaired_bodies").unwrap(), 0);
    db.exec(c"DROP TRIGGER fail_second_cached_projection").unwrap();
    repair_cached(&profile, &mailbox).unwrap();
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_repaired_bodies").unwrap(), 2);
    assert_eq!(reader.read_scene(1, 11).unwrap().text, "First body.");
    assert_eq!(reader.read_scene(1, 12).unwrap().text, "Second body.");
}

#[test]
fn caught_up_v2_repairs_genuine_cached_mail_without_provider_or_synthetic_authors() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("shipped.sqlite");
    let mailbox = legacy_at(&profile, 2);
    let db = Db::open_readonly(&profile).unwrap();
    assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 2);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM sqlite_master WHERE name='mail_authors'").unwrap(), 0);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_feed_upgrade").unwrap(), 0);

    let before = fs::read(&profile).unwrap();
    let reader = Store::open(&profile).unwrap();
    assert_eq!(reader.read_scene(1, 11).unwrap().text, "First body.");
    assert_eq!(reader.read_scene(1, 12).unwrap().text, "Second body.");
    assert_eq!(fs::read(&profile).unwrap(), before, "v2 explicit reads must not initialize repair");
    let report = repair_cached(&profile, &mailbox).unwrap();
    assert_eq!((report.repaired, report.more), (2, false));
    assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 4);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM remote WHERE id=1 AND active=5 AND epoch=5 AND through_uid=12").unwrap(), 1);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM mail_authors").unwrap(), 0);
    let reader = Store::open(&profile).unwrap();
    for (offset, raw) in RAW.into_iter().enumerate() {
        let id = 11 + offset as i64;
        let q = db.prepare(c"SELECT m.id,m.uid,m.raw,m.sender,v.date,v.read,v.flagged,m.flags
            FROM imap_messages m JOIN messages v ON v.id=m.id WHERE m.id=? AND m.epoch=5").unwrap();
        q.bind_int(1, id).unwrap();
        assert!(q.row().unwrap());
        assert_eq!((q.integer(0), q.integer(1), q.bytes(2).unwrap().as_slice()), (id, id, raw));
        assert_eq!(q.bytes(3).unwrap(), b"Legacy display text");
        assert_eq!(q.integer(4), 1_700_000_000_000 + id);
        assert_eq!((q.integer(5), q.integer(6), q.integer(7)), (i64::from(id == 11), i64::from(id == 12), 0));
        assert_eq!(reader.read_scene(1, id).unwrap().text, ["First body.", "Second body."][offset]);
    }
}

#[test]
fn noncanonical_v2_date_sweep_or_cleanup_cannot_be_adopted() {
    let tmp = Fixture::new();
    for (name, change) in [
        ("date-index", c"DROP INDEX imap_by_date; CREATE INDEX imap_by_date ON imap_dates(id,date_ms)"),
        ("sweep", c"ALTER TABLE imap_sweep ADD COLUMN other_owner INTEGER"),
        ("cleanup", c"DROP TRIGGER imap_clear_metadata;
            CREATE TRIGGER imap_clear_metadata AFTER DELETE ON imap_messages
            BEGIN DELETE FROM imap_flag_overrides WHERE id=old.id; END"),
    ] {
        let profile = tmp.0.join(name);
        let mailbox = legacy_at(&profile, 2);
        Db::open(&profile).unwrap().exec(change).unwrap();
        let before = fs::read(&profile).unwrap();
        assert!(repair_cached(&profile, &mailbox).is_err(), "unexpected adoption: {name}");
        assert_eq!(fs::read(&profile).unwrap(), before, "{name} changed after a refusal");
    }
}
