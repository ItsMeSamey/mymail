use super::{inbox, part_for, register, source, Fixture};
use crate::sync::sqlite::Db;
use std::{fs, path::Path};

// Keep the literal from the originally shipped v1 schema, not the current migration code.
fn downgrade(profile: &Path) {
    Db::open(profile).unwrap().exec(c"BEGIN IMMEDIATE; ALTER TABLE mirror DROP COLUMN first_scan_pending; DROP TABLE maildir_cids; DROP TABLE maildir_cid_usage; DROP TABLE maildir_reply; DROP TABLE maildir_repair; DROP TABLE mail_authors;
DROP VIEW messages; DROP INDEX maildir_messages_date;
ALTER TABLE maildir_messages RENAME TO fixture_messages;
CREATE TABLE maildir_messages(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_key BLOB NOT NULL UNIQUE,
    flags INTEGER NOT NULL, modified INTEGER NOT NULL, nanos INTEGER NOT NULL,
    bytes INTEGER NOT NULL, subject TEXT NOT NULL
);
INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject)
    SELECT id,source_key,flags,modified,nanos,bytes,subject FROM fixture_messages;
DROP TABLE fixture_messages;
CREATE INDEX maildir_messages_date ON maildir_messages((modified*1000+nanos/1000000) DESC,id DESC);
CREATE VIEW messages AS SELECT id,1 folder_id,subject,(modified*1000+nanos/1000000) date,(flags & 8)!=0 deleted,
    0 empty,id message_part_id,NULL encryption_type,(flags & 4)!=0 read,(flags & 32)!=0 flagged
    FROM maildir_messages;
DROP VIEW message_parts;
ALTER TABLE maildir_bodies RENAME TO fixture_bodies;
CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL);
INSERT INTO maildir_bodies(id,body) SELECT id,body FROM fixture_bodies WHERE html=0;
DROP TABLE fixture_bodies;
CREATE VIEW message_parts AS SELECT id,id root,NULL parent,'text/plain' mime_type,NULL display_name,
    '8bit' encoding,'utf-8' charset,1 data_location,body data,0 seq
    FROM maildir_bodies;
PRAGMA user_version=1; COMMIT").unwrap();
}

#[test]
fn explicit_offline_account_picker_never_prepares_a_registered_v1_maildir() {
    let f = Fixture::new();
    register(&f.profile,&f.maildir).unwrap();
    downgrade(&f.profile);
    let bytes = fs::read(&f.profile).unwrap();
    let missing = crate::App::open(&f.root.join("missing.sqlite"));
    assert_eq!(missing.open_existing_account(&f.profile).err().as_deref(), Some(crate::store::NOT_LOCAL_ACCOUNT));
    let account=crate::tests::Fixture::new();
    account.populate();
    let active=crate::App::open(&account.path());
    let visit=active.account_switch_source().unwrap();
    assert_eq!(active.open_another_account(&visit,&f.profile).err().as_deref(),Some(crate::store::NOT_LOCAL_ACCOUNT));
    assert_eq!(fs::read(&f.profile).unwrap(),bytes);
    assert_version(&Db::open_readonly(&f.profile).unwrap(),1);
    assert!(!f.root.join("missing.sqlite").exists());
}

fn assert_version(db: &Db, expected: i64) {
    let version = db.prepare(c"PRAGMA user_version").unwrap();
    assert!(version.row().unwrap());
    assert_eq!(version.integer(0), expected);
}

fn assert_passive_v2(db: &Db) {
    assert_version(db, 2);
    let tables = db.prepare(c"SELECT 1 FROM sqlite_master WHERE name IN ('mail_authors','maildir_repair','maildir_reply','maildir_cids','maildir_cid_usage')").unwrap();
    assert!(!tables.row().unwrap());
}

fn rich_root(db: &Db, folder: i64, id: i64) -> Option<i64> {
    let stmt = db
        .prepare(
            c"SELECT p.id FROM messages m JOIN message_parts p ON p.id=m.message_part_id
        JOIN folders f ON f.id=m.folder_id AND f.visible=1
        WHERE m.id=? AND m.folder_id=? AND m.deleted=0 AND m.empty=0 AND m.encryption_type IS NULL
        AND p.parent=-1 AND p.root=p.id",
        )
        .unwrap();
    stmt.bind_int(1, id).unwrap();
    stmt.bind_int(2, folder).unwrap();
    stmt.row().unwrap().then(|| stmt.integer(0))
}

fn sender(db: &Db, id: i64) -> Option<Vec<u8>> {
    let row = db
        .prepare(c"SELECT sender_list,sender_list IS NULL FROM messages WHERE id=?")
        .unwrap();
    row.bind_int(1, id).unwrap();
    assert!(row.row().unwrap());
    (row.integer(1) == 0).then(|| row.bytes(0).unwrap())
}

#[test]
fn owned_v1_upgrades_once_and_preserves_the_readable_body_and_ids() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f.message("before", "Saved subject", "Offline text.");
    assert_eq!(f.sync(), (1, 0, 0));
    downgrade(&f.profile);
    let (reader, folder) = inbox(&f.profile);
    assert_eq!(reader.folder_list().unwrap().0[0].display_name(&crate::catalog::FolderNames::from_ids(&["fr"])), "Boîte de réception");
    let id = reader.messages(folder).unwrap()[0].0;
    let part = part_for(&f.profile, id);
    assert!(reader.read_scene(folder, id).is_err());
    let db = Db::open_readonly(&f.profile).unwrap();
    assert_eq!(rich_root(&db, folder, id), None);
    {
        let old = db
            .prepare(c"SELECT data FROM message_parts WHERE id=? AND root=id")
            .unwrap();
        old.bind_int(1, part).unwrap();
        assert!(old.row().unwrap());
        assert_eq!(old.bytes(0).unwrap(), b"Offline text.");
    }
    drop(db);
    fs::rename(&f.maildir, f.root.join("offline")).unwrap();
    let competing = Db::open(&f.profile).unwrap();
    competing.exec(c"BEGIN IMMEDIATE").unwrap();
    assert_eq!(
        source(&f.profile).unwrap().as_deref(),
        Some(f.maildir.as_path())
    );
    assert_version(&competing, 1);
    competing.exec(c"ROLLBACK").unwrap();
    crate::sync::prepare_profile(&f.profile).unwrap();
    assert_passive_v2(&competing);
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_eq!(part_for(&f.profile, id), part);
    assert_eq!(
        reader.messages(folder).unwrap(),
        [(id, "Saved subject".to_owned())]
    );
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "Offline text.");
    let db = Db::open(&f.profile).unwrap();
    assert_eq!(rich_root(&db, folder, id), Some(part));
    assert!(reader.direct_reply(folder, id, false).unwrap().is_none());
    assert_eq!(
        sender(&db, id),
        None,
        "offline v1 has no authoritative sender"
    );
    {
        assert_passive_v2(&db);
        let meta = db.prepare(c"SELECT id,parent,seq,
            CASE WHEN length(mime_type)<=127 THEN lower(mime_type) END,
            CASE WHEN length(content_id)<=1024 THEN content_id END,
            CASE WHEN coalesce(length(header),0)<=65536 AND coalesce(display_name,'')=''
              AND coalesce(length(charset),0)<=128 AND coalesce(length(encoding),0)<=128 THEN 1 ELSE 0 END,
            CASE WHEN length(header)<=65536 THEN header END,
            CASE WHEN length(charset)<=128 THEN charset END, CASE WHEN length(encoding)<=128 THEN encoding END,data_location
            FROM message_parts WHERE root=? LIMIT 1025").unwrap();
        meta.bind_int(1, part).unwrap();
        assert!(meta.row().unwrap());
        assert_eq!(
            (meta.integer(0), meta.integer(1), meta.integer(2)),
            (part, -1, 0)
        );
        assert_eq!(meta.bytes(3).unwrap(), b"text/plain");
        assert!(meta.bytes(4).unwrap().is_empty());
        assert_eq!(meta.integer(5), 1);
        assert!(meta.bytes(6).unwrap().is_empty());
        assert_eq!(meta.bytes(7).unwrap(), b"utf-8");
        assert_eq!(meta.bytes(8).unwrap(), b"8bit");
        assert_eq!(meta.integer(9), 1);
        assert!(!meta.row().unwrap());
        let body = db
            .prepare(
                c"SELECT data FROM message_parts WHERE id=? AND root=? AND data_location=1
            AND typeof(data)='blob' AND length(data)<=1048576",
            )
            .unwrap();
        body.bind_int(1, part).unwrap();
        body.bind_int(2, part).unwrap();
        assert!(body.row().unwrap());
        assert_eq!(body.bytes(0).unwrap(), b"Offline text.");
    }
    // An ordinary subsequent lookup must still work when another writer owns the slot.
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    assert_eq!(
        source(&f.profile).unwrap().as_deref(),
        Some(f.maildir.as_path())
    );
    db.exec(c"ROLLBACK").unwrap();
}

#[test]
fn unexpected_v1_view_is_rejected_without_modifying_the_profile() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f.message("before", "Retain this", "Unmodified.");
    assert_eq!(f.sync(), (1, 0, 0));
    downgrade(&f.profile);
    Db::open(&f.profile).unwrap().exec(c"BEGIN IMMEDIATE; DROP VIEW message_parts;
        CREATE VIEW message_parts AS SELECT id,id root,0 parent,'text/plain' mime_type,NULL display_name,
        '8bit' encoding,'utf-8' charset,1 data_location,body data,0 seq FROM maildir_bodies;
        COMMIT").unwrap();
    let previous = fs::read(&f.profile).unwrap();
    assert!(crate::sync::prepare_profile(&f.profile).is_err());
    assert_eq!(fs::read(&f.profile).unwrap(), previous);
}

#[test]
fn migrated_v1_repairs_uncached_html_once_without_replacing_the_message() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    fs::write(f.maildir.join("new/html"), b"Subject: Fixture card\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<strong>Fixture</strong> &amp; card").unwrap();
    assert_eq!(f.sync(), (1, 0, 0));

    let (reader, folder) = inbox(&f.profile);
    let id = reader.messages(folder).unwrap()[0].0;
    let rows = [(id, "Fixture card".to_owned())];
    assert_eq!(
        reader.read_scene(folder, id).unwrap().text.trim(),
        "Fixture & card"
    );

    downgrade(&f.profile);
    assert_eq!(
        source(&f.profile).unwrap().as_deref(),
        Some(f.maildir.as_path())
    );
    let db = Db::open_readonly(&f.profile).unwrap();
    assert_version(&db, 1);
    crate::sync::prepare_profile(&f.profile).unwrap();
    assert_eq!(reader.messages(folder).unwrap(), rows);
    assert!(reader.read_scene(folder, id).is_err());
    assert_passive_v2(&db);

    assert_eq!(f.sync_outcome(), crate::sync::Outcome::MoreAvailable { added: 0, updated: 1, removed: 0 });
    assert_version(&db, 9);
    assert_eq!(reader.messages(folder).unwrap(), rows);
    assert_eq!(
        reader.read_scene(folder, id).unwrap().text.trim(),
        "Fixture & card"
    );
    assert_eq!(f.sync(), (0, 0, 0));
}

#[test]
fn sender_projection_tracks_a_changed_from_header_without_stale_data() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let raw = f.message("sender", "Contact", "First text.");
    assert_eq!(f.sync(), (1, 0, 0));
    let (reader, folder) = inbox(&f.profile);
    let id = reader.messages(folder).unwrap()[0].0;
    let db = Db::open_readonly(&f.profile).unwrap();
    assert_eq!(
        sender(&db, id).as_deref(),
        Some(b"Example <fixture@example.invalid>".as_slice())
    );
    fs::write(
        raw,
        b"Subject: No sender\r\nContent-Type: text/plain\r\n\r\nUpdated text.",
    )
    .unwrap();
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(
        reader.messages(folder).unwrap(),
        [(id, "No sender".to_owned())]
    );
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "Updated text.");
    assert_eq!(sender(&db, id), None);
}

#[test]
fn offline_v2_preserves_labels_and_bodies_but_invents_no_typed_authors() {
    let f = Fixture::new();
    fs::File::create(&f.profile).unwrap();
    let db = Db::open(&f.profile).unwrap();
    // The shipped v2 DDL includes ALTER's exact representation in sqlite_master.
    // Do not derive this fixture by deleting columns from the current schema.
    db.exec(c"BEGIN IMMEDIATE; PRAGMA application_id=0x534d444d;
CREATE TABLE mirror(source BLOB NOT NULL);
CREATE TABLE maildir_messages(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_key BLOB NOT NULL UNIQUE,
    flags INTEGER NOT NULL, modified INTEGER NOT NULL, nanos INTEGER NOT NULL,
    bytes INTEGER NOT NULL, subject TEXT NOT NULL
);
ALTER TABLE maildir_messages ADD COLUMN sender TEXT;
CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL, html INTEGER NOT NULL DEFAULT 0);
CREATE INDEX maildir_messages_date ON maildir_messages((modified*1000+nanos/1000000) DESC,id DESC);
CREATE VIEW folders AS SELECT 1 id,'Inbox' name,'INBOX' server_id,'inbox' type,1 visible;
CREATE VIEW messages AS SELECT id,1 folder_id,subject,(modified*1000+nanos/1000000) date,(flags & 8)!=0 deleted,
    0 empty,id message_part_id,NULL encryption_type,(flags & 4)!=0 read,(flags & 32)!=0 flagged,sender AS sender_list
    FROM maildir_messages;
CREATE VIEW message_parts AS SELECT id,id root,-1 parent,
    CASE html WHEN 1 THEN 'text/html' ELSE 'text/plain' END mime_type,NULL display_name,
    '8bit' encoding,'utf-8' charset,1 data_location,body data,0 seq,NULL header,NULL content_id
    FROM maildir_bodies;
PRAGMA user_version=2;
INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject,sender) VALUES
    (17,x'61',0,90,1,74,'Saved','Help <decoy@example.invalid> <actual@example.invalid>'),
    (42,x'62',0,40,2,19,'Opaque','Only a label');
INSERT INTO maildir_bodies(id,body) VALUES(17,CAST('Retained text.' AS BLOB))").unwrap();
    {
        let reg = db.prepare(c"INSERT INTO mirror(source) VALUES(?)").unwrap();
        reg.bind_blob(1, &super::super::path_bytes(&f.maildir)).unwrap();
        assert!(!reg.row().unwrap());
    }
    db.exec(c"COMMIT").unwrap();
    assert!(db.prepare(c"SELECT 1 FROM mail_authors").is_err());
    let (reader, folder) = inbox(&f.profile);
    let original = reader.messages(folder).unwrap();
    assert_eq!(original, [(17, "Saved".to_owned()), (42, "Opaque".to_owned())]);
    assert_eq!(reader.read_scene(folder, 17).unwrap().text, "Retained text.");
    fs::rename(&f.maildir, f.root.join("offline")).unwrap();
    assert_eq!(source(&f.profile).unwrap().as_deref(), Some(f.maildir.as_path()));
    assert_passive_v2(&db);
    register(&f.profile, &f.maildir).unwrap();
    assert_passive_v2(&db);
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_eq!(reader.messages(folder).unwrap(), original);
    assert_eq!(part_for(&f.profile, 17), 17);
    assert_eq!(part_for(&f.profile, 42), 42);
    assert_eq!(reader.read_scene(folder, 17).unwrap().text, "Retained text.");
    assert!(reader.read_scene(folder, 42).is_err());
    assert_eq!(sender(&db, 17).as_deref(),
        Some(b"Help <decoy@example.invalid> <actual@example.invalid>".as_slice()));
    assert_eq!(sender(&db, 42).as_deref(), Some(b"Only a label".as_slice()));
    for id in [17, 42] {
        assert!(reader.direct_reply(folder, id, false).unwrap().is_none());
    }
    assert_passive_v2(&db);
}
