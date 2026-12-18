// Synthetic original RFC822 sources only. Historical display rows are not reply authority.
use super::{inbox, register, source, Fixture, Outcome};
use crate::sync::sqlite::Db;
use std::{fs, path::PathBuf};

fn fixture() -> Fixture {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f
}

fn mail(f: &Fixture, file: &str, headers: &str, body: &str) -> PathBuf {
    let path = f.maildir.join(file);
    fs::write(&path, format!("Subject: Correspondence\r\n{headers}\r\n\r\n{body}")).unwrap();
    path
}

// V4 admits only slot 1. Keep the originally published definition intact.
fn v4(f: &Fixture, body_checkpoint: Option<(i64, i64)>) {
    let db = Db::open(&f.profile).unwrap();
    db.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; DROP TABLE maildir_cids; DROP TABLE maildir_cid_usage; DROP TABLE maildir_reply; DROP TABLE maildir_repair;
        CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot=1),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor));
        PRAGMA user_version=4")).unwrap();
    if let Some((cursor, ceiling)) = body_checkpoint {
        let q = db.prepare(c"INSERT INTO maildir_repair VALUES(1,?,?)").unwrap();
        q.bind_int(1, cursor).unwrap();
        q.bind_int(2, ceiling).unwrap();
        assert!(!q.row().unwrap());
    }
    db.exec(c"COMMIT").unwrap();
}

fn cursors(db: &Db) -> Vec<(i64,i64,i64)> {
    let q = db.prepare(c"SELECT slot,cursor,ceiling FROM maildir_repair ORDER BY slot").unwrap();
    let mut result = Vec::new();
    while q.row().unwrap() { result.push((q.integer(0), q.integer(1), q.integer(2))); }
    result
}

// Outer None means uninspected; Some(None) means matching source with no single address.
fn route(db: &Db, id: i64) -> Option<Option<String>> {
    let q = db.prepare(c"SELECT address,address IS NULL FROM maildir_reply WHERE id=?").unwrap();
    q.bind_int(1, id).unwrap();
    q.row().unwrap().then(|| (q.integer(1)==0).then(|| String::from_utf8(q.bytes(0).unwrap()).unwrap()))
}

fn assert_no_cid_schema(db: &Db) {
    let names = db.prepare(c"SELECT 1 FROM sqlite_master WHERE name IN ('maildir_cids','maildir_cid_usage')").unwrap();
    assert!(!names.row().unwrap());
}

#[test]
fn historical_reply_rejects_same_stat_source_with_different_visible_body() {
    let f = fixture();
    let path = mail(&f, "new/letter", "From: author@example.invalid\r\nReply-To: old@example.invalid", "First body.");
    let old = fs::metadata(&path).unwrap();
    assert_eq!(f.sync(), (1, 0, 0));
    let (reader, folder) = inbox(&f.profile);
    let rows = reader.messages(folder).unwrap();
    let id = rows[0].0;
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "First body.");
    v4(&f, None);
    mail(&f, "new/letter", "From: author@example.invalid\r\nReply-To: new@example.invalid", "Other body.");
    fs::OpenOptions::new().write(true).open(&path).unwrap().set_modified(old.modified().unwrap()).unwrap();
    let changed = fs::metadata(&path).unwrap();
    assert_eq!((changed.len(), changed.modified().unwrap()), (old.len(), old.modified().unwrap()));
    assert_eq!(f.sync(), (0, 0, 0));
    assert_eq!(reader.messages(folder).unwrap(), rows);
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "First body.");
    let db = Db::open_readonly(&f.profile).unwrap();
    assert_eq!(route(&db, id), None);
    assert!(cursors(&db).is_empty());
}

#[test]
fn passive_v4_open_does_not_write_and_upgrade_preserves_inflight_body_range() {
    let f = fixture();
    let headers = "From: Author <from@example.invalid>\r\nReply-To: reply@example.invalid";
    for key in ["new/a","new/b","new/c"] { mail(&f,key,headers,"Original body."); }
    assert_eq!(f.sync(), (3, 0, 0));
    v4(&f, Some((1, 3)));
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"DELETE FROM maildir_bodies WHERE id=2").unwrap();
    let before = fs::read(&f.profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    crate::sync::prepare_profile(&f.profile).unwrap();
    assert_eq!(source(&f.profile).unwrap().as_deref(), Some(f.maildir.as_path()));
    assert_eq!(cursors(&db), [(1,1,3)]);
    assert!(db.prepare(c"SELECT 1 FROM maildir_reply").is_err());
    assert_no_cid_schema(&db);
    db.exec(c"ROLLBACK").unwrap();
    assert_eq!(fs::read(&f.profile).unwrap(), before);

    {
        // Observe the real writer before its first pass; dropping it rolls back.
        let pending = super::super::writer(&f.profile, &f.maildir, crate::sync::Refresh::Manual).unwrap();
        assert_eq!(cursors(&pending), [(1,1,3),(2,0,3)]);
    }
    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added:0, updated:1, removed:0 });
    assert_eq!(cursors(&db), [(2,0,3)]);
    assert_eq!(route(&db,2), Some(Some("reply@example.invalid".to_owned())));
    assert_eq!(route(&db,1), None);
    assert_eq!(f.sync(), (0,2,0));
    assert!(cursors(&db).is_empty());
    for id in 1..=3 { assert_eq!(route(&db,id), Some(Some("reply@example.invalid".to_owned()))); }
}

#[test]
fn unrecognized_v4_repair_definition_is_not_replaced() {
    let f = fixture();
    f.message("one", "Saved", "Cached data");
    assert_eq!(f.sync(), (1,0,0));
    v4(&f, None);
    Db::open(&f.profile).unwrap().exec(c"DROP TABLE maildir_repair;
        CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY,cursor INTEGER,ceiling INTEGER)").unwrap();
    let before = fs::read(&f.profile).unwrap();
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_eq!(fs::read(&f.profile).unwrap(), before);
    assert_no_cid_schema(&Db::open_readonly(&f.profile).unwrap());
    let (reader,folder) = inbox(&f.profile);
    let id = reader.messages(folder).unwrap()[0].0;
    assert_eq!(reader.read_scene(folder,id).unwrap().text, "Cached data");
}

#[test]
fn reply_backfill_uses_four_exact_sources_and_never_promotes_opaque_or_oversized_mail() {
    let f = fixture();
    let from = "From: =?utf-8?Q?Displayed_=3Cdecoy=40example.invalid=3E?= <author@example.invalid>";
    mail(&f,"new/a",&format!("{from}\r\nReply-To: desk@example.invalid"),"A");
    mail(&f,"new/b",&format!("{from}\r\nReply-To: first@example.invalid, second@example.invalid"),"B");
    mail(&f,"new/c",&format!("{from}\r\nList-Post: <mailto:list@example.invalid>"),"C");
    mail(&f,"new/d","From: first@example.invalid, second@example.invalid","D");
    mail(&f,"cur/e!2,FS",from,"E");
    let opaque = format!("{from}\r\nReply-To: desk@example.invalid\r\nContent-Type: application/octet-stream");
    mail(&f,"new/f",&opaque,"data");
    let large = mail(&f,"new/g",&format!("{from}\r\nReply-To: desk@example.invalid"),"x");
    fs::OpenOptions::new().write(true).open(large).unwrap().set_len((1 << 20) + 1).unwrap();
    assert_eq!(f.sync(), (7,0,0));
    v4(&f,None);
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"CREATE TEMP TABLE old_metadata AS SELECT *,NULL AS has_attachments FROM maildir_messages;
        CREATE TEMP TABLE old_bodies AS SELECT * FROM maildir_bodies;
        CREATE TEMP TABLE old_authors AS SELECT * FROM mail_authors").unwrap();

    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added:0, updated:1, removed:0 });
    assert_eq!(cursors(&db), [(2,4,7)]);
    assert_eq!(route(&db,1), Some(Some("desk@example.invalid".to_owned())));
    for id in 2..=4 { assert_eq!(route(&db,id), Some(None)); }
    for id in 5..=7 { assert_eq!(route(&db,id), None); }

    assert_eq!(f.sync(), (0,1,0));
    assert!(cursors(&db).is_empty());
    assert_eq!(route(&db,5), Some(Some("author@example.invalid".to_owned())));
    for id in 6..=7 { assert_eq!(route(&db,id), None, "unverified is not inspected NULL"); }
    assert_eq!(f.sync(), (0,0,0));
    let q = db.prepare(c"SELECT EXISTS(SELECT * FROM old_metadata EXCEPT SELECT * FROM maildir_messages)
        OR EXISTS(SELECT * FROM maildir_messages EXCEPT SELECT * FROM old_metadata)
        OR EXISTS(SELECT * FROM old_authors EXCEPT SELECT * FROM mail_authors)
        OR EXISTS(SELECT * FROM mail_authors EXCEPT SELECT * FROM old_authors)
        OR EXISTS(SELECT * FROM old_bodies EXCEPT SELECT * FROM maildir_bodies)
        OR EXISTS(SELECT * FROM maildir_bodies EXCEPT SELECT * FROM old_bodies)").unwrap();
    assert!(q.row().unwrap());
    assert_eq!(q.integer(0),0);
    let (store, folder) = inbox(&f.profile);
    assert_eq!(store.messages(folder).unwrap().len(), 7); // Publish this exact folder version.
    assert_eq!(store.direct_reply(folder,1,true).unwrap().map(|value| value.recipient),
        Some("desk@example.invalid".to_owned()));
    assert!(store.direct_reply(folder,2,true).unwrap().is_none());
}

#[test]
fn mismatching_historical_subject_null_sender_or_body_kind_is_not_route_evidence() {
    let f = fixture();
    let from = "From: real@example.invalid\r\nReply-To: replies@example.invalid";
    for key in ["new/a", "new/b", "new/c"] { mail(&f,key,from,"Plain data."); }
    assert_eq!(f.sync(),(3,0,0));
    v4(&f,None);
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"UPDATE maildir_messages SET subject='Different historic subject' WHERE id=1;
        UPDATE maildir_messages SET sender=NULL WHERE id=2;
        UPDATE maildir_bodies SET html=1 WHERE id=3").unwrap();
    assert_eq!(f.sync(),(0,0,0));
    assert!(cursors(&db).is_empty());
    for id in 1..=3 { assert_eq!(route(&db,id), None); }
}

#[test]
fn v6_negative_routes_are_reconsidered_once_on_explicit_bounded_sync() {
    let f = fixture();
    let announcement = "From: author@example.invalid\r\nList-Post: NO (announcements)";
    for key in ["new/a","new/b","new/c","new/d","new/e","new/f","new/g","new/h"] {
        mail(&f, key, announcement, "Original.");
    }
    mail(&f, "new/i", "From: author@example.invalid\r\nList-Post: <mailto:list@example.invalid>", "Original.");
    mail(&f, "new/j", "From: author@example.invalid\r\nReply-To: desk@example.invalid", "Original.");
    assert_eq!(f.sync(),(10,0,0));
    let db = Db::open(&f.profile).unwrap();
    // Last two old negatives cannot prove the original body / sole typed author.
    db.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; ALTER TABLE maildir_reply DROP COLUMN thread; DROP TABLE maildir_repair;
        CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot IN (1,2)),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor));
        UPDATE maildir_reply SET address=NULL WHERE id<=9;
        UPDATE maildir_bodies SET body=CAST('Different' AS BLOB) WHERE id=7;
        UPDATE mail_authors SET address='different@example.invalid' WHERE message_id=8;
        PRAGMA user_version=6; COMMIT")).unwrap();

    let before = fs::read(&f.profile).unwrap();
    crate::sync::prepare_profile(&f.profile).unwrap();
    let automatic = || crate::sync::run_automatic(&f.profile).unwrap();
    assert_eq!(automatic(), Outcome::Synced { added:0, updated:0, removed:0 });
    assert_eq!(fs::read(&f.profile).unwrap(), before);
    let offline = f.root.join("unavailable");
    fs::rename(&f.maildir, &offline).unwrap();
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_eq!(fs::read(&f.profile).unwrap(), before);
    fs::rename(offline, &f.maildir).unwrap();

    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added:0, updated:4, removed:0 });
    assert_eq!(cursors(&db), [(3,4,10)]);
    // Directory notifications still import new files without advancing this manual repair.
    mail(&f, "new/k", announcement, "New delivery.");
    assert_eq!(automatic(), Outcome::Synced { added:1, updated:0, removed:0 });
    assert_eq!(cursors(&db), [(3,4,10)]);
    assert_eq!(route(&db,11),Some(Some("author@example.invalid".into())));
    assert_eq!(route(&db,5),Some(None));
    // Lose the sixth file after scanning. The staged fifth route and cursor roll back together.
    let scanned = crate::sync::maildir::scan(&f.maildir).unwrap();
    let path = f.maildir.join("new/f");
    let held = f.root.join("held");
    fs::rename(&path, &held).unwrap();
    assert!(super::super::apply(&f.profile, &f.maildir, &scanned).is_err());
    assert_eq!(cursors(&db), [(3,4,10)]);
    assert_eq!(route(&db,5),Some(None));
    fs::rename(held, path).unwrap();
    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added:0, updated:2, removed:0 });
    assert_eq!(cursors(&db), [(3,8,10)]);
    assert_eq!(f.sync(),(0,0,0));
    for id in 1..=6 {
        assert_eq!(route(&db,id),Some(Some("author@example.invalid".into())));
    }
    for id in 7..=9 { assert_eq!(route(&db,id),Some(None)); }
    assert_eq!(route(&db,10),Some(Some("desk@example.invalid".into())));
    assert!(cursors(&db).is_empty());
    let (store, folder) = inbox(&f.profile);
    assert_eq!(store.messages(folder).unwrap().len(),11);
    assert_eq!(store.direct_reply(folder,1,true).unwrap().unwrap().recipient,"author@example.invalid");
    assert!(store.direct_reply(folder,7,true).unwrap().is_none());
    let after = fs::read(&f.profile).unwrap();
    assert_eq!(f.sync(),(0,0,0));
    assert_eq!(fs::read(&f.profile).unwrap(),after);
}

#[test]
fn announcement_repair_cannot_install_a_new_explicit_or_ordinary_route() {
    let f = fixture();
    mail(&f, "new/a", "From: author@example.invalid", "Visible.");
    mail(&f, "new/b", "From: author@example.invalid\r\nList-Post: NO\r\nReply-To: author@example.invalid", "Visible.");
    mail(&f, "new/c", "From: author@example.invalid\r\nList-Post: NO", "Visible.");
    assert_eq!(f.sync(),(3,0,0));
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"UPDATE maildir_reply SET address=NULL WHERE id<=2;
        INSERT INTO maildir_repair VALUES(1,1,3),(2,2,3),(3,0,3)").unwrap();
    assert_eq!(f.sync_outcome(),Outcome::MoreAvailable { added:0,updated:0,removed:0 });
    assert_eq!(cursors(&db),[(1,1,3),(2,2,3)]);
    assert_eq!(route(&db,1),Some(None));
    assert_eq!(route(&db,2),Some(None));
    assert_eq!(route(&db,3),Some(Some("author@example.invalid".into())));
}
