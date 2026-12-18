// Maildir merge/migration tests; image rendering and decoding have separate coverage.
use super::{inbox, Fixture};
use crate::sync::{self, sqlite::Db, Outcome};
use std::{ffi::CStr, fmt::Write as _, fs};

const PIXEL: &str = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMQMDgAAAFUAQGOs9cCAAAAAElFTkSuQmCC";

fn fixture() -> Fixture {
    let f = Fixture::new();
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    f
}
fn pass(f: &Fixture, added: usize, updated: usize, removed: usize) {
    assert_eq!(sync::run_pending(&f.profile).unwrap(), Outcome::Synced { added, updated, removed });
}
fn related(subject: &str, stem: &str, count: usize) -> String {
    let mut raw = format!("From: Zed <z@example.invalid>, Amy <a@example.invalid>\r\nReply-To: desk@example.invalid\r\nSubject: {subject}\r\nMIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=b\r\n\r\n--b\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>{subject}</p>");
    for i in 0..count {
        write!(raw, "<img src=\"cid:{stem}{i}@local\" alt=\"Pixel {i}\">").unwrap();
    }
    for i in 0..count {
        write!(raw, "\r\n--b\r\nContent-Type: image/png\r\nContent-ID: <{stem}{i}@local>\r\nContent-Transfer-Encoding: base64\r\nContent-Disposition: inline\r\n\r\n{PIXEL}").unwrap();
    }
    raw.push_str("\r\n--b--\r\n");
    raw
}

fn scalar(db: &Db, sql: &CStr) -> i64 {
    let q = db.prepare(sql).unwrap();
    assert!(q.row().unwrap());
    q.integer(0)
}
fn id(db: &Db, subject: &str) -> i64 {
    let q = db.prepare(c"SELECT id FROM maildir_messages WHERE subject=?").unwrap();
    q.bind_text(1, subject).unwrap();
    assert!(q.row().unwrap());
    q.integer(0)
}
fn parts(db: &Db, id: i64, stem: &str, count: usize) {
    let q = db.prepare(c"SELECT cid,encoding,wire FROM maildir_cids WHERE message_id=? ORDER BY cid").unwrap();
    q.bind_int(1,id).unwrap();
    for i in 0..count {
        assert!(q.row().unwrap());
        assert_eq!(q.bytes(0).unwrap(), format!("{stem}{i}@local").as_bytes());
        assert_eq!(q.bytes(1).unwrap(), b"base64");
        assert_eq!(q.bytes(2).unwrap(), PIXEL.as_bytes());
    }
    assert!(!q.row().unwrap());
}
fn usage(db: &Db, rows: i64) {
    let q = db.prepare(c"SELECT records,wire_bytes,(SELECT COUNT(*) FROM maildir_cids),
        (SELECT coalesce(SUM(length(wire)),0) FROM maildir_cids) FROM maildir_cid_usage WHERE slot=1").unwrap();
    assert!(q.row().unwrap());
    let bytes = rows * PIXEL.len() as i64;
    assert_eq!((q.integer(0),q.integer(1),q.integer(2),q.integer(3)), (rows,bytes,rows,bytes));
}

#[test]
fn v5_explicit_migration_preserves_mail_publication_and_external_drafts() {
    let f = fixture();
    let path = f.maildir.join("cur/letter!2,FS");
    let raw = related("Historical", "old", 1);
    fs::write(&path,&raw).unwrap();
    let plain = f.message("plain", "No image", "Text alone.");
    let plain_raw = fs::read(&plain).unwrap();
    pass(&f,2,0,0);
    let db = Db::open(&f.profile).unwrap();
    let letter = id(&db,"Historical");
    let text = id(&db,"No image");
    db.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; ALTER TABLE maildir_reply DROP COLUMN thread; DROP TABLE maildir_cids; DROP TABLE maildir_cid_usage; DROP TABLE maildir_repair;
        CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot IN (1,2)),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor));
        PRAGMA user_version=5; COMMIT")).unwrap();
    let data = f.root.join("draft-app-data");
    let verify_drafts = crate::draft::saved_before_mirror_upgrade(&data,&f.profile);
    let check_mail = || {
        let q = db.prepare(c"SELECT read,flagged,address FROM messages m JOIN maildir_reply r ON r.id=m.id WHERE m.id=?").unwrap();
        q.bind_int(1,letter).unwrap();
        assert!(q.row().unwrap());
        assert_eq!((q.integer(0),q.integer(1)),(1,1));
        assert_eq!(q.bytes(2).unwrap(), b"desk@example.invalid");
        let q = db.prepare(c"SELECT position,label,address FROM mail_authors WHERE message_id=? ORDER BY position").unwrap();
        q.bind_int(1,letter).unwrap();
        for (pos,label,address) in [(0,"Zed","z@example.invalid"),(1,"Amy","a@example.invalid")] {
            assert!(q.row().unwrap());
            assert_eq!(q.integer(0),pos);
            assert_eq!(q.bytes(1).unwrap(),label.as_bytes());
            assert_eq!(q.bytes(2).unwrap(),address.as_bytes());
        }
        assert!(!q.row().unwrap());
        let (store,folder) = inbox(&f.profile);
        let rows = store.messages(folder).unwrap();
        assert_eq!(rows.len(),2);
        assert!(rows.contains(&(letter,"Historical".into())) && rows.contains(&(text,"No image".into())));
        assert_eq!(store.read_scene(folder,text).unwrap().text,"Text alone.");
    };
    let before = fs::read(&f.profile).unwrap();
    sync::prepare_profile(&f.profile).unwrap();
    check_mail();
    assert_eq!(fs::read(&f.profile).unwrap(),before,"passive v5 open wrote to mirror");
    pass(&f,0,0,0);
    assert_eq!(scalar(&db,c"PRAGMA user_version"),9);
    check_mail();
    usage(&db,0); // An unchanged historical message is not re-read for optional images.
    let version = scalar(&db,c"PRAGMA data_version");
    pass(&f,0,0,0);
    assert_eq!(scalar(&db,c"PRAGMA data_version"),version);
    assert_eq!(fs::read(&path).unwrap(),raw.as_bytes());
    assert_eq!(fs::read(&plain).unwrap(),plain_raw);
    verify_drafts();
}

#[test]
fn flags_keep_wire_replacement_and_removal_retire_only_the_owned_parts() {
    let f = fixture();
    let raw = related("Original", "badge", 2);
    let path = f.maildir.join("new/letter");
    fs::write(&path,&raw).unwrap();
    let other = f.maildir.join("new/neighbour");
    fs::write(&other,related("Neighbour","badge",1)).unwrap();
    pass(&f,2,0,0);
    let db = Db::open_readonly(&f.profile).unwrap();
    let letter = id(&db,"Original");
    let neighbour = id(&db,"Neighbour");
    parts(&db,letter,"badge",2);
    let moved = f.maildir.join("cur/letter!2,S");
    fs::rename(path,&moved).unwrap();
    pass(&f,0,1,0);
    parts(&db,letter,"badge",2);
    usage(&db,3);
    assert_eq!(fs::read(&moved).unwrap(),raw.as_bytes());

    let replacement = related("Replacement body", "now", 1);
    fs::write(&moved,&replacement).unwrap();
    pass(&f,0,1,0);
    assert_eq!(id(&db,"Replacement body"),letter);
    parts(&db,letter,"now",1);
    parts(&db,neighbour,"badge",1);
    usage(&db,2);
    fs::remove_file(other).unwrap();
    pass(&f,0,0,1);
    parts(&db,neighbour,"",0);
    parts(&db,letter,"now",1);
    usage(&db,1);
    assert_eq!(fs::read(&moved).unwrap(),replacement.as_bytes());
}

#[test]
fn at_record_limit_merge_reuses_later_removals_and_replaced_messages_capacity() {
    let f = fixture();
    // Fill exactly 2048 records without large payloads or a synthetic ledger.
    for i in 0..512 {
        let key = format!("m{i:03}");
        fs::write(f.maildir.join("new").join(&key),related(&key,"badge",4)).unwrap();
    }
    pass(&f,512,0,0);
    let db = Db::open_readonly(&f.profile).unwrap();
    usage(&db,2048);
    let keep = id(&db,"m000");
    let gone = id(&db,"m511");
    fs::write(f.maildir.join("new/z-full"),related("Mail still arrives","skip",1)).unwrap();
    pass(&f,1,0,0);
    parts(&db,id(&db,"Mail still arrives"),"",0);
    usage(&db,2048);

    fs::remove_file(f.maildir.join("new/m511")).unwrap();
    fs::write(f.maildir.join("new/m000"),related("Longer replacement","current",4)).unwrap();
    fs::write(f.maildir.join("new/a-first"),related("Sorted before removal","early",4)).unwrap();
    pass(&f,1,1,1);
    usage(&db,2048);
    assert_eq!(id(&db,"Longer replacement"),keep);
    parts(&db,keep,"current",4);
    parts(&db,gone,"",0);
    parts(&db,id(&db,"Sorted before removal"),"early",4);
}

#[test]
fn failed_asset_insert_rolls_back_metadata_prior_assets_and_usage() {
    let f = fixture();
    let source = f.maildir.join("new/letter");
    fs::write(&source,related("Before","original",2)).unwrap();
    pass(&f,1,0,0);
    let db = Db::open_readonly(&f.profile).unwrap();
    let letter = id(&db,"Before");
    let version = scalar(&db,c"PRAGMA data_version");
    let after = related("Updated letter","new",3);
    fs::write(&source,&after).unwrap();
    {
        // Fault only this connection after validating the real schema. FAIL keeps
        // the trigger's marker until the writer drops and rolls back the whole pass.
        let writer = super::super::writer(&f.profile,&f.maildir,crate::sync::Refresh::Manual).unwrap();
        writer.exec(c"CREATE TEMP TABLE reached(id INTEGER);
            CREATE TEMP TRIGGER fail_second BEFORE INSERT ON main.maildir_cids
            WHEN NEW.cid='new1@local' BEGIN INSERT INTO reached VALUES(NEW.message_id);
            SELECT RAISE(FAIL,'synthetic asset failure'); END").unwrap();
        let entries = sync::maildir::scan(&f.maildir).unwrap();
        assert!(super::super::synchronize(&writer, &entries, sync::Refresh::Manual, None).is_err());
        assert_eq!(scalar(&writer,c"SELECT id FROM reached"),letter);
    }
    assert_eq!(scalar(&db,c"PRAGMA data_version"),version);
    assert_eq!(id(&db,"Before"),letter);
    parts(&db,letter,"original",2);
    usage(&db,2);
    pass(&f,0,1,0);
    assert_eq!(id(&db,"Updated letter"),letter);
    parts(&db,letter,"new",3);
    usage(&db,3);
    assert_eq!(fs::read(&source).unwrap(),after.as_bytes());
}
