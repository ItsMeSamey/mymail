use super::{inbox, part_for, register, source, Fixture};
use crate::sync::sqlite::Db;
use std::{fs, path::Path};

// Keep the literal from the originally shipped v1 schema, not the current migration code.
fn downgrade(profile: &Path) {
    Db::open(profile).unwrap().exec(c"BEGIN IMMEDIATE;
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
    assert_eq!(
        source(&f.profile).unwrap().as_deref(),
        Some(f.maildir.as_path())
    );
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_eq!(part_for(&f.profile, id), part);
    assert_eq!(
        reader.messages(folder).unwrap(),
        [(id, "Saved subject".to_owned())]
    );
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "Offline text.");
    let db = Db::open(&f.profile).unwrap();
    assert_eq!(rich_root(&db, folder, id), Some(part));
    assert_eq!(
        sender(&db, id),
        None,
        "offline v1 has no authoritative sender"
    );
    {
        let version = db.prepare(c"PRAGMA user_version").unwrap();
        assert!(version.row().unwrap());
        assert_eq!(version.integer(0), 2);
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
    assert!(source(&f.profile).is_err());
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
    assert_eq!(reader.messages(folder).unwrap(), rows);
    assert!(reader.read_scene(folder, id).is_err());

    assert_eq!(f.sync(), (0, 1, 0));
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
