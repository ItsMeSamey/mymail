use super::{apply, register, source};
use crate::store::Store;
use crate::sync::{maildir, Outcome};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
#[path = "registered_selection_tests.rs"]
mod registered_selection_tests;
#[path = "first_scan_tests.rs"]
mod first_scan_tests;
#[path = "attachment_store_tests.rs"]
mod attachment_store_tests;
#[path = "cid_store_tests.rs"]
mod cid_store_tests;
#[path = "reply_repair_tests.rs"]
mod reply_repair_tests;
#[path = "repair_tests.rs"]
mod repair_tests;
#[path = "upgrade_tests.rs"]
mod upgrade_tests;

struct Fixture {
    root: PathBuf,
    maildir: PathBuf,
    profile: PathBuf,
}

impl Fixture {
    fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let root = loop {
            let dir = std::env::temp_dir().join(format!(
                "maildir-store-test-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            match fs::create_dir(&dir) {
                Ok(()) => break dir,
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("creating synthetic mailbox directory: {e}"),
            }
        };
        let maildir = root.join("source");
        for folder in ["new", "cur", "tmp"] {
            fs::create_dir_all(maildir.join(folder)).unwrap();
        }
        let maildir = fs::canonicalize(maildir).unwrap();
        Self {
            profile: root.join("profile.db"),
            root,
            maildir,
        }
    }

    fn message(&self, key: &str, subject: &str, body: &str) -> PathBuf {
        let path = self.maildir.join("new").join(key);
        fs::write(&path, format!(
            "From: Example <fixture@example.invalid>\r\nSubject: {subject}\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n{body}"
        )).unwrap();
        path
    }

    fn sync_outcome(&self) -> Outcome {
        super::apply_current(&self.profile, &self.maildir, crate::sync::Refresh::Manual).unwrap()
    }

    fn sync(&self) -> (usize, usize, usize) {
        match self.sync_outcome() {
            Outcome::Synced {
                added,
                updated,
                removed,
            } => (added, updated, removed),
            other => panic!("expected a completed sync, got {other:?}"),
        }
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.root);
    }
}

fn inbox(profile: &Path) -> (Store, i64) {
    let store = Store::open(profile).unwrap();
    let folders = store.folders().unwrap();
    let (id, _) = folders
        .into_iter()
        .find(|(_, name)| name.eq_ignore_ascii_case("inbox"))
        .unwrap();
    (store, id)
}

fn part_for(profile: &Path, message: i64) -> i64 {
    let db = crate::sync::sqlite::Db::open_readonly(profile).unwrap();
    let statement = db
        .prepare(c"SELECT message_part_id FROM messages WHERE id=?")
        .unwrap();
    statement.bind_int(1, message).unwrap();
    assert!(statement.row().unwrap());
    statement.integer(0)
}

#[test]
fn ordinary_inventory_does_not_block_a_winner_or_publish_a_stale_scan() {
    use crate::sync::{Refresh, sqlite::Db};
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f.message("01", "Fixture", "Text");
    let file = fs::File::open(&f.profile).unwrap();
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"BEGIN").unwrap();
    super::verified_source(&db, &f.maildir, Refresh::Manual).unwrap();
    let before = super::revision(&db).unwrap();
    db.exec(c"COMMIT").unwrap();
    let snapshot = maildir::snapshot(&f.maildir).unwrap();
    assert_eq!(f.sync(), (1, 0, 0));
    snapshot.verify().unwrap(); // Directory stamps alone cannot identify this race.
    let failure = super::begin_writer(db, &f.profile, &f.maildir, Refresh::Manual,
        Some(&file), false, Some(before)).err().unwrap();
    assert!(failure.contains("changed during the scan"));
    assert_eq!(f.sync(), (0, 0, 0));
}

#[test]
fn desktop_reads_synced_mail_and_flag_renames_preserve_identity() {
    let f = Fixture::new();
    assert_eq!(source(&f.profile).unwrap(), None);
    assert!(!f.profile.exists());
    register(&f.profile, &f.maildir).unwrap();
    assert_eq!(
        source(&f.profile).unwrap().as_deref(),
        Some(f.maildir.as_path())
    );
    let new = f.message("01", "Lou's notes — part 1", "One line.\nLou's next line.");
    let original = fs::read(&new).unwrap();
    assert_eq!(f.sync(), (1, 0, 0));
    let id = {
        let (store, folder) = inbox(&f.profile);
        let rows = store.messages(folder).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].1, "Lou's notes — part 1");
        assert_eq!(
            store.read_scene(folder, rows[0].0).unwrap().text,
            "One line.\nLou's next line."
        );
        rows[0].0
    };
    let part = part_for(&f.profile, id);
    assert_eq!(f.sync(), (0, 0, 0));
    let current = f
        .maildir
        .join("cur")
        .join(if cfg!(windows) { "01!2,FS" } else { "01:2,FS" });
    fs::rename(new, &current).unwrap();
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(part_for(&f.profile, id), part);
    {
        let (store, folder) = inbox(&f.profile);
        assert_eq!(
            store.messages(folder).unwrap(),
            [(id, "Lou's notes — part 1".to_owned())]
        );
        assert_eq!(
            store.read_scene(folder, id).unwrap().text,
            "One line.\nLou's next line."
        );
    }
    assert_eq!(fs::read(&current).unwrap(), original);
    fs::remove_file(current).unwrap();
    f.message("02", "Replacement", "Published by the next pass.");
    assert_eq!(f.sync(), (1, 0, 1));
    let (store, folder) = inbox(&f.profile);
    let rows = store.messages(folder).unwrap();
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].1, "Replacement");
    assert_ne!(rows[0].0, id);
    assert!(store.read_scene(folder, id).is_err());
    let db = crate::sync::sqlite::Db::open_readonly(&f.profile).unwrap();
    let stmt = db
        .prepare(c"SELECT 1 FROM maildir_bodies WHERE id=?")
        .unwrap();
    stmt.bind_int(1, part).unwrap();
    assert!(
        !stmt.row().unwrap(),
        "body storage must be pruned with its message"
    );
}

#[test]
fn flags_only_delta_never_writes_body_authors_or_reply() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let new = f.message("one", "Subject", "Preserve this text.");
    assert_eq!(f.sync(), (1, 0, 0));
    fs::rename(new, f.maildir.join("cur/one!2,S")).unwrap();
    let entries = maildir::scan(&f.maildir).unwrap();
    let db = crate::sync::sqlite::Db::open(&f.profile).unwrap();
    db.exec(
        c"CREATE TEMP TRIGGER noadd BEFORE INSERT ON main.maildir_bodies
            BEGIN SELECT RAISE(ABORT,'unexpected body insert'); END;
        CREATE TEMP TRIGGER noedit BEFORE UPDATE ON main.maildir_bodies
            BEGIN SELECT RAISE(ABORT,'unexpected body update'); END;
        CREATE TEMP TRIGGER nodrop BEFORE DELETE ON main.maildir_bodies
            BEGIN SELECT RAISE(ABORT,'unexpected body delete'); END;
        CREATE TEMP TRIGGER author_add BEFORE INSERT ON main.mail_authors
            BEGIN SELECT RAISE(ABORT,'unexpected author insert'); END;
        CREATE TEMP TRIGGER author_edit BEFORE UPDATE ON main.mail_authors
            BEGIN SELECT RAISE(ABORT,'unexpected author update'); END;
        CREATE TEMP TRIGGER author_drop BEFORE DELETE ON main.mail_authors
            BEGIN SELECT RAISE(ABORT,'unexpected author delete'); END;
        CREATE TEMP TRIGGER reply_add BEFORE INSERT ON main.maildir_reply
            BEGIN SELECT RAISE(ABORT,'unexpected reply insert'); END;
        CREATE TEMP TRIGGER reply_edit BEFORE UPDATE ON main.maildir_reply
            BEGIN SELECT RAISE(ABORT,'unexpected reply update'); END;
        CREATE TEMP TRIGGER reply_drop BEFORE DELETE ON main.maildir_reply
            BEGIN SELECT RAISE(ABORT,'unexpected reply delete'); END;
        BEGIN IMMEDIATE",
    )
    .unwrap();
    assert_eq!(
        super::changes::synchronize(&db, &entries, super::schema::version(&db).unwrap()).unwrap(),
        Outcome::Synced {
            added: 0,
            updated: 1,
            removed: 0
        }
    );
    db.exec(c"COMMIT").unwrap();
}

#[test]
fn same_size_subsecond_replacement_refreshes_an_open_reader() {
    use std::time::{Duration, UNIX_EPOCH};
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let second = UNIX_EPOCH + Duration::from_secs(1_700_000_000);
    let path = f.message("same-size", "Subject", "Body A");
    let stamp = |ms| {
        let mtime = second + Duration::from_millis(ms);
        fs::OpenOptions::new()
            .write(true)
            .open(&path)
            .unwrap()
            .set_modified(mtime)
            .unwrap();
        fs::metadata(&path).unwrap().modified().unwrap()
    };
    let first = stamp(100);
    assert_eq!(f.sync(), (1, 0, 0));
    let (reader, folder) = inbox(&f.profile);
    let id = reader.messages(folder).unwrap()[0].0;
    f.message("same-size", "Subject", "Body B");
    let latest = stamp(800);
    assert_ne!(first, latest, "fixture requires subsecond file timestamps");
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "Body B");
}

#[test]
fn stale_snapshot_rolls_back_adds_and_pruning() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let old = f.message("baseline", "Retained subject", "Retained body.");
    assert_eq!(f.sync(), (1, 0, 0));
    fs::remove_file(old).unwrap();
    f.message("a", "Should roll back", "Pending.");
    let lost = f.message("z", "Vanished", "Previously present.");
    let snapshot = maildir::scan(&f.maildir).unwrap();
    fs::remove_file(lost).unwrap();
    assert!(apply(&f.profile, &f.maildir, &snapshot).is_err());
    {
        let (store, folder) = inbox(&f.profile);
        let rows = store.messages(folder).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].1, "Retained subject");
        assert_eq!(
            store.read_scene(folder, rows[0].0).unwrap().text,
            "Retained body."
        );
    }
    assert_eq!(f.sync(), (1, 0, 1));
}

#[test]
fn replacement_of_unavailable_body_recovers_without_stale_text() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let key = "same-message";
    let path = f.message(key, "Available", "First version.");
    assert_eq!(f.sync(), (1, 0, 0));
    let (reader, folder) = inbox(&f.profile);
    let id = reader.messages(folder).unwrap()[0].0;
    assert_eq!(
        reader.read_scene(folder, id).unwrap().text,
        "First version."
    );
    fs::write(
        path,
        b"Subject: Document\r\nContent-Type: application/pdf\r\n\r\n%PDF fixture",
    )
    .unwrap();
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(
        reader.messages(folder).unwrap(),
        [(id, "Document".to_owned())]
    );
    assert!(reader.read_scene(folder, id).is_err());
    f.message(key, "Available again", "New body.");
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(reader.read_scene(folder, id).unwrap().text, "New body.");
}

#[test]
fn rejects_an_existing_empty_or_unrelated_profile_without_changes() {
    let f = Fixture::new();
    fs::write(&f.profile, b"").unwrap();
    assert!(register(&f.profile, &f.maildir).is_err());
    assert_eq!(fs::metadata(&f.profile).unwrap().len(), 0);
    {
        let db = crate::sync::sqlite::Db::open(&f.profile).unwrap();
        db.exec(c"CREATE TABLE settings(name TEXT); INSERT INTO settings VALUES('unchanged')")
            .unwrap();
    }
    let original = fs::read(&f.profile).unwrap();
    assert!(register(&f.profile, &f.maildir).is_err());
    assert!(apply(&f.profile, &f.maildir, &[]).is_err());
    assert_eq!(fs::read(&f.profile).unwrap(), original);
}

#[test]
fn supplied_source_must_match_registered_source_even_for_empty_snapshot() {
    let f = Fixture::new();
    let other = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f.message("owned", "Owned message", "Local source.");
    assert_eq!(f.sync(), (1, 0, 0));
    assert!(apply(&f.profile, &other.maildir, &[]).is_err());
    let (store, folder) = inbox(&f.profile);
    assert_eq!(store.messages(folder).unwrap()[0].1, "Owned message");
}

#[test]
fn synced_authors_keep_addresses_separate_from_decoded_labels_and_follow_replacements() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let path = f.maildir.join("new/authors");
    fs::write(&path, concat!(
        "From: =?UTF-8?Q?First_=3Cdecoy=40example.invalid=3E?= <zed@example.invalid>,\r\n",
        " =?UTF-8?Q?Andr=C3=A9?= <alpha@example.invalid>\r\n",
        "Subject: Author fixture\r\n\r\nSynthetic body."
    )).unwrap();
    assert_eq!(f.sync(), (1, 0, 0));
    let (store, folder) = inbox(&f.profile);
    let id = store.messages(folder).unwrap()[0].0;
    let assert_authors = |expected: &[(&str, &str)]| {
        let db = crate::sync::sqlite::Db::open_readonly(&f.profile).unwrap();
        let stmt = db.prepare(c"SELECT position,address,label FROM mail_authors WHERE message_id=? ORDER BY position").unwrap();
        stmt.bind_int(1, id).unwrap();
        for (position, &(address, label)) in expected.iter().enumerate() {
            assert!(stmt.row().unwrap());
            assert_eq!(stmt.integer(0), position as i64);
            assert_eq!(stmt.bytes(1).unwrap(), address.as_bytes());
            assert_eq!(stmt.bytes(2).unwrap(), label.as_bytes());
        }
        assert!(!stmt.row().unwrap());
    };
    assert_authors(&[
        ("zed@example.invalid", "First <decoy@example.invalid>"),
        ("alpha@example.invalid", "André"),
    ]);
    f.message("authors", "Changed author", "Updated.");
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(store.messages(folder).unwrap()[0].0, id);
    assert_authors(&[("fixture@example.invalid", "Example")]);
    fs::remove_file(path).unwrap();
    assert_eq!(f.sync(), (0, 0, 1));
    assert_authors(&[]);
}

#[test]
fn compact_recipient_evidence_follows_the_original_body_and_never_a_repair() {
    use crate::sync::sqlite::Db;
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let path = f.maildir.join("new/recipients");
    let original = b"From: a@example.invalid\r\nX-Other: private\r\nTo: First <one@example.invalid>,\r\n one@example.invalid\r\nCc: two@example.invalid\r\nBcc: three@example.invalid\r\n\r\nBody";
    let retained = b"To: First <one@example.invalid>, one@example.invalid\r\nCc: two@example.invalid\r\nBcc: three@example.invalid\r\n\r\n";
    let db = Db::open(&f.profile).unwrap();
    let evidence = || {
        let q = db.prepare(c"SELECT typeof(recipient_headers)='blob',recipient_headers FROM maildir_bodies").unwrap();
        if q.row().unwrap() && q.integer(0) == 1 { Some(q.bytes(1).unwrap()) } else { None }
    };
    fs::write(&path, original).unwrap();
    assert_eq!(f.sync(), (1,0,0));
    assert_eq!(evidence().as_deref(), Some(retained.as_slice()));
    fs::write(&path, b"To: one@example.invalid\r\nTo: other@example.invalid\r\n\r\nReplacement").unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert_eq!(evidence(), None);
    fs::write(&path, original).unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert_eq!(evidence().as_deref(), Some(retained.as_slice()));
    db.exec(c"DELETE FROM maildir_bodies; INSERT INTO maildir_repair SELECT 1,0,max(id) FROM maildir_messages").unwrap();
    assert_eq!(f.sync(), (0,1,0));
    let body = db.prepare(c"SELECT typeof(body)='blob' AND recipient_headers IS NULL FROM maildir_bodies").unwrap();
    assert!(body.row().unwrap() && body.integer(0)==1);
    drop(body);
    fs::remove_file(path).unwrap();
    assert_eq!(f.sync(), (0,0,1));
    assert!(!db.prepare(c"SELECT id FROM maildir_bodies").unwrap().row().unwrap());
}

#[test]
fn only_explicit_v11_upgrade_adds_an_empty_recipient_slot_to_old_bodies() {
    use crate::sync::sqlite::Db;
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f.message("old", "Original", "Still readable");
    assert_eq!(f.sync(), (1,0,0));
    let db = Db::open(&f.profile).unwrap();
    db.exec(crate::tests::pre_forward_maildir!("", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; PRAGMA user_version=11")).unwrap();
    assert!(!super::owns_recipient_schema(&db).unwrap());
    crate::sync::prepare_profile(&f.profile).unwrap();
    crate::sync::run_automatic(&f.profile).unwrap();
    assert_eq!(super::schema::version(&db).unwrap(), 11);
    assert_eq!(f.sync(), (0,0,0));
    assert!(super::owns_recipient_schema(&db).unwrap());
    let body = db.prepare(c"SELECT body,recipient_headers IS NULL FROM maildir_bodies").unwrap();
    assert!(body.row().unwrap() && body.integer(1)==1);
    assert_eq!(body.bytes(0).unwrap().as_slice(), b"Still readable");
    drop(body);
    db.exec(c"CREATE TABLE unowned(value)").unwrap();
    assert!(!super::owns_recipient_schema(&db).unwrap());
}

#[test]
fn forward_evidence_contains_only_the_original_quote_fields_and_follows_body_transactions() {
    use crate::sync::sqlite::Db;
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let path = f.maildir.join("new/letter");
    fs::write(&path, b"From: a@example.invalid\r\nSubject: One  \r\n two\r\nTo: b@example.invalid\r\nBcc: hidden@example.invalid\r\nReferences: <ancestor@fixture.invalid>\r\nMessage-ID: <own@fixture.invalid>\r\n\r\nOriginal.").unwrap();
    assert_eq!(f.sync(), (1,0,0));
    let db = Db::open(&f.profile).unwrap();
    let evidence = || {
        let q = db.prepare(c"SELECT forward_headers FROM maildir_bodies WHERE typeof(forward_headers)='blob'").unwrap();
        q.row().unwrap().then(|| q.bytes(0).unwrap())
    };
    let expected = b"From: a@example.invalid\r\nSubject: One  \r\n two\r\nTo: b@example.invalid\r\nMessage-ID: <own@fixture.invalid>\r\n\r\n";
    assert_eq!(evidence().as_deref(), Some(expected.as_slice()));
    for mutation in [
        c"UPDATE maildir_bodies SET body=x'00'", c"UPDATE maildir_bodies SET rowid=99",
        c"UPDATE mirror SET source=x'2f62'", c"DELETE FROM mirror",
        c"UPDATE maildir_messages SET source_key=x'01'", c"UPDATE maildir_messages SET rowid=99",
        c"DELETE FROM maildir_messages; INSERT INTO maildir_messages(id,source_key,modified,nanos,bytes,subject,flags) VALUES(1,x'02',0,0,4,'New',0)",
    ] {
        db.exec(c"BEGIN").unwrap();
        db.exec(mutation).unwrap();
        assert!(evidence().is_none());
        db.exec(c"ROLLBACK").unwrap();
        assert_eq!(evidence().as_deref(), Some(expected.as_slice()));
    }
    db.exec(c"UPDATE maildir_messages SET flags=4; UPDATE mirror SET first_scan_pending=0").unwrap();
    assert_eq!(evidence().as_deref(), Some(expected.as_slice()));
    db.exec(c"UPDATE maildir_bodies SET body=x'01'").unwrap();
    assert!(evidence().is_none());
    let q = db.prepare(c"SELECT typeof(recipient_headers)='blob' FROM maildir_bodies").unwrap();
    assert!(q.row().unwrap() && q.integer(0)==1);
    drop(q);
    fs::write(path, b"Content-Type: text/plain; format=flowed\r\n\r\nChanged.").unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert!(evidence().is_none());
}
