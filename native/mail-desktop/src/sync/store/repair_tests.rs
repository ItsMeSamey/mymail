use super::{inbox, register, source, Fixture};
use super::super::repair;
use crate::sync::{maildir, sqlite::Db, Outcome};
use std::{fs, path::Path};

const BODY: &[u8] = b"From: First <first@example.invalid>\r\nSubject: Two parts\r\nContent-Type: multipart/alternative; boundary=fixture\r\n\r\n--fixture\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nRecovered letter\r\n--fixture--\r\n";

fn fixture() -> Fixture {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    f
}

fn multipart(f: &Fixture, subpath: &str) {
    fs::write(f.maildir.join(subpath), BODY).unwrap();
}

// V3 has the same message, source, author and body schemas, no repair table.
// Removing a projection models the old parser declining a MIME body.
fn v3(f: &Fixture, missing: &std::ffi::CStr) {
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE; ALTER TABLE maildir_messages DROP COLUMN has_attachments; DROP TABLE maildir_cids; DROP TABLE maildir_cid_usage; DROP TABLE maildir_reply; DROP TABLE maildir_repair; PRAGMA user_version=3").unwrap();
    db.exec(missing).unwrap();
    db.exec(c"COMMIT").unwrap();
}

// Exercise the shipped migration but isolate the historical body budget in these
// slot-1 cases. The end-to-end v3 case below drains both slots without intervention.
fn body_only(f: &Fixture, missing: &std::ffi::CStr) {
    v3(f, missing);
    let db = super::super::writer(&f.profile, &f.maildir, crate::sync::Refresh::Manual).unwrap();
    db.exec(c"DELETE FROM maildir_repair WHERE slot=2; COMMIT").unwrap();
}

fn assert_passive_v3(db: &Db) {
    let version = db.prepare(c"PRAGMA user_version").unwrap();
    assert!(version.row().unwrap());
    assert_eq!(version.integer(0), 3);
    let table = db.prepare(c"SELECT 1 FROM sqlite_master WHERE name IN ('maildir_repair','maildir_reply','maildir_cids','maildir_cid_usage')").unwrap();
    assert!(!table.row().unwrap());
}

fn tracking(path: &Path) -> Option<(i64, i64)> {
    let db = Db::open_readonly(path).unwrap();
    let q = db.prepare(c"SELECT cursor,ceiling FROM maildir_repair WHERE slot=1").unwrap();
    q.row().unwrap().then(|| (q.integer(0), q.integer(1)))
}

fn body_count(profile: &Path) -> i64 {
    let db = Db::open_readonly(profile).unwrap();
    let q = db.prepare(c"SELECT count(*) FROM maildir_bodies").unwrap();
    assert!(q.row().unwrap());
    q.integer(0)
}

#[test]
fn unchanged_v3_multipart_repairs_four_per_pass_without_rewriting_mail() {
    let f = fixture();
    for key in ["new/a", "cur/b!2,FS", "new/c", "new/d", "new/e", "new/f"] {
        multipart(&f, key);
    }
    assert_eq!(f.sync(), (6, 0, 0));
    let db = Db::open(&f.profile).unwrap();
    let (reader, folder) = inbox(&f.profile);
    let rows = reader.messages(folder).unwrap();
    assert_eq!(rows.len(), 6);
    v3(&f, c"DELETE FROM maildir_bodies");
    db.exec(c"CREATE TEMP TABLE old_metadata AS SELECT *,NULL AS has_attachments FROM maildir_messages;
        CREATE TEMP TABLE old_authors AS SELECT * FROM mail_authors").unwrap();
    let image = fs::read(&f.profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    crate::sync::prepare_profile(&f.profile).unwrap(); // Actual UI startup entry point.
    assert_eq!(source(&f.profile).unwrap().as_deref(), Some(f.maildir.as_path()));
    register(&f.profile, &f.maildir).unwrap();
    assert_passive_v3(&db);
    assert!(reader.read_scene(folder, rows[0].0).is_err());
    db.exec(c"ROLLBACK").unwrap();
    assert_eq!(fs::read(&f.profile).unwrap(), image, "passive startup cannot change a v3 profile");

    // A failed first active scan must not publish the staged schema, version or cursor.
    let offline = f.root.join("offline");
    fs::rename(&f.maildir, &offline).unwrap();
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_passive_v3(&db);
    fs::rename(offline, &f.maildir).unwrap();
    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added: 0, updated: 4, removed: 0 });
    assert_eq!(tracking(&f.profile), Some((4, 6)));
    assert_eq!(body_count(&f.profile), 4);
    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added: 0, updated: 2, removed: 0 });
    assert_eq!(tracking(&f.profile), None);
    // Slot 1 populated the routes while it had the matching bodies open.
    // Slot 2 still needs a separate pass to retire its checkpoint.
    assert_eq!(f.sync_outcome(), Outcome::Synced { added: 0, updated: 0, removed: 0 });
    let pending = db.prepare(c"SELECT 1 FROM maildir_repair").unwrap();
    assert!(!pending.row().unwrap());
    assert_eq!(f.sync(), (0, 0, 0));
    assert_eq!(rows, reader.messages(folder).unwrap());
    for (id, _) in rows {
        assert_eq!(reader.read_scene(folder, id).unwrap().text.trim(), "Recovered letter");
    }
    let q = db.prepare(c"SELECT EXISTS(SELECT * FROM old_metadata EXCEPT SELECT * FROM maildir_messages)
        OR EXISTS(SELECT * FROM maildir_messages EXCEPT SELECT * FROM old_metadata)
        OR EXISTS(SELECT * FROM old_authors EXCEPT SELECT * FROM mail_authors)
        OR EXISTS(SELECT * FROM mail_authors EXCEPT SELECT * FROM old_authors)").unwrap();
    assert!(q.row().unwrap());
    assert_eq!(q.integer(0), 0, "repair may change bodies, not metadata or author records");
}

#[test]
fn legacy_index_walk_counts_cached_rows_and_stops_at_its_original_ceiling() {
    let f = fixture();
    for index in 0..16 {
        f.message(&format!("cached-{index:02}"), "Cached", "Existing body");
    }
    multipart(&f, "new/last");
    assert_eq!(f.sync(), (17, 0, 0));
    body_only(&f, c"DELETE FROM maildir_bodies WHERE id=17");
    assert_eq!(f.sync_outcome(), Outcome::MoreAvailable { added: 0, updated: 0, removed: 0 });
    assert_eq!(tracking(&f.profile), Some((16, 17)));
    assert_eq!(body_count(&f.profile), 16);
    f.message("new-arrival", "New", "Not legacy");
    assert_eq!(f.sync_outcome(), Outcome::Synced { added: 1, updated: 1, removed: 0 });
    assert_eq!(tracking(&f.profile), None);
    assert_eq!(f.sync(), (0, 0, 0));
}

#[test]
fn attempts_include_present_trashed_and_exactly_one_mib_but_skip_missing_and_oversized() {
    let f = fixture();
    const MIB: u64 = 1 << 20;
    for (key, len) in [("above", MIB + 1), ("at-limit", MIB), ("opaque", 128)] {
        let file = f.maildir.join("new").join(key);
        fs::write(&file, b"Content-Type: application/octet-stream\r\n\r\n").unwrap();
        fs::OpenOptions::new().write(true).open(file).unwrap().set_len(len).unwrap();
    }
    multipart(&f, "cur/trashed!2,T");
    multipart(&f, "new/removed");
    assert_eq!(f.sync(), (5, 0, 0));
    body_only(&f, c"DELETE FROM maildir_bodies");
    fs::remove_file(f.maildir.join("new/removed")).unwrap();
    let entries = maildir::scan(&f.maildir).unwrap();
    let db = super::super::writer(&f.profile, &f.maildir, crate::sync::Refresh::Manual).unwrap();
    let plan = repair::plan(&db, &entries, crate::sync::Refresh::Manual).unwrap();
    let mut attempted = Vec::new();
    let progress = repair::pass_with(&db, &entries, plan, |entry| {
        attempted.push(entry.key().to_vec());
        Ok(None)
    }).unwrap();
    assert_eq!((progress.updated, progress.more), (0, false));
    assert_eq!(attempted, [b"at-limit".to_vec(), b"opaque".to_vec(), b"trashed".to_vec()]);
    db.exec(c"COMMIT").unwrap();
    assert_eq!(tracking(&f.profile), None, "opaque input is attempted only once");
    assert_eq!(f.sync(), (0, 0, 1));
    assert_eq!(f.sync(), (0, 0, 0));
}

#[test]
fn failed_second_body_insert_rolls_back_both_projection_and_checkpoint() {
    let f = fixture();
    multipart(&f, "new/a");
    multipart(&f, "new/b");
    assert_eq!(f.sync(), (2, 0, 0));
    body_only(&f, c"DELETE FROM maildir_bodies");
    // Exercise rollback of an already persisted cursor (rather than migration rollback).
    let initial = tracking(&f.profile);
    assert_eq!(initial, Some((0, 2)));
    let entries = maildir::scan(&f.maildir).unwrap();
    {
        // The statement abort is not a transaction rollback. Dropping the connection
        // also discards the successfully inserted first projection.
        let db = Db::open(&f.profile).unwrap();
        db.exec(c"CREATE TEMP TRIGGER fail_body BEFORE INSERT ON main.maildir_bodies WHEN NEW.id=2
            BEGIN SELECT RAISE(ABORT,'injected body storage error'); END; BEGIN IMMEDIATE").unwrap();
        let plan = repair::plan(&db, &entries, crate::sync::Refresh::Manual).unwrap();
        let mut attempts = 0;
        let result = repair::pass_with(&db, &entries, plan, |_| {
            attempts += 1;
            Ok(Some((false, "Recovered letter".to_owned())))
        });
        assert!(result.is_err());
        assert_eq!(attempts, 2);
    }
    assert_eq!(body_count(&f.profile), 0);
    assert_eq!(tracking(&f.profile), initial);
    assert_eq!(f.sync(), (0, 2, 0));
    assert_eq!(body_count(&f.profile), 2);
    assert_eq!(tracking(&f.profile), None);
}

#[test]
fn one_pass_counts_flag_repair_and_content_replacement_once_each() {
    let f = fixture();
    multipart(&f, "new/flags");
    f.message("rewrite", "Original subject", "Old text.");
    assert_eq!(f.sync(), (2, 0, 0));
    let (reader, folder) = inbox(&f.profile);
    let before = reader.messages(folder).unwrap();
    let flagged = before.iter().find(|row| row.1 == "Two parts").unwrap().0;
    let replaced = before.iter().find(|row| row.1 == "Original subject").unwrap().0;
    body_only(&f, c"DELETE FROM maildir_bodies");
    fs::rename(f.maildir.join("new/flags"), f.maildir.join("cur/flags!2,FS")).unwrap();
    f.message("rewrite", "Revised subject", "This body came from the ordinary content update.");

    // Both bodies are absent and eligible by size. The flag-only delta counts
    // once even though repair inserts its body. The content delta inserts its
    // own body; a second repair insert for this ID would violate its primary key.
    assert_eq!(f.sync(), (0, 2, 0));
    let after = reader.messages(folder).unwrap();
    assert_eq!(after.len(), 2);
    assert!(after.contains(&(flagged, "Two parts".to_owned())));
    assert!(after.contains(&(replaced, "Revised subject".to_owned())));
    assert_eq!(reader.read_scene(folder, flagged).unwrap().text.trim(), "Recovered letter");
    assert_eq!(reader.read_scene(folder, replaced).unwrap().text, "This body came from the ordinary content update.");
    let db = Db::open_readonly(&f.profile).unwrap();
    let row = db.prepare(c"SELECT read,flagged FROM messages WHERE id=?").unwrap();
    row.bind_int(1, flagged).unwrap();
    assert!(row.row().unwrap());
    assert_eq!((row.integer(0), row.integer(1)), (1, 1));
    drop(row);
    assert_eq!(tracking(&f.profile), None);
    assert_eq!(f.sync(), (0, 0, 0));
}

#[test]
fn repaired_trashed_mail_stays_hidden_and_restores_without_a_source_read() {
    let f = fixture();
    multipart(&f, "cur/hidden!2,FT");
    let trashed = f.maildir.join("cur/hidden!2,FT");
    let original = fs::read(&trashed).unwrap();
    assert_eq!(f.sync(), (1, 0, 0));
    let db = Db::open_readonly(&f.profile).unwrap();
    let state = || {
        let q = db.prepare(c"SELECT id,flags FROM maildir_messages").unwrap();
        assert!(q.row().unwrap());
        let value = (q.integer(0), q.integer(1));
        assert!(!q.row().unwrap());
        value
    };
    let (id, flags) = state();
    assert_eq!(flags, i64::from(maildir::TRASHED | maildir::FLAGGED));
    let (reader, folder) = inbox(&f.profile);
    assert!(reader.messages(folder).unwrap().is_empty());
    body_only(&f, c"DELETE FROM maildir_bodies");
    assert_eq!(f.sync(), (0, 1, 0));
    assert_eq!(body_count(&f.profile), 1);
    assert_eq!(tracking(&f.profile), None);
    assert_eq!(state(), (id, flags));
    assert!(reader.messages(folder).unwrap().is_empty());
    assert!(reader.read_scene(folder, id).is_err());
    assert_eq!(fs::read(&trashed).unwrap(), original);

    let restored = f.maildir.join("cur/hidden!2,F");
    fs::rename(trashed, &restored).unwrap();
    let snapshot = maildir::scan(&f.maildir).unwrap();
    let parked = f.maildir.join("tmp/parked");
    fs::rename(&restored, &parked).unwrap(); // Contents cannot be fetched from the cached scan path.
    let result = super::apply(&f.profile, &f.maildir, &snapshot);
    fs::rename(parked, &restored).unwrap();
    assert_eq!(result.unwrap(), super::Outcome::Synced { added: 0, updated: 1, removed: 0 });
    assert_eq!(state(), (id, i64::from(maildir::FLAGGED)));
    assert_eq!(reader.messages(folder).unwrap(), [(id, "Two parts".to_owned())]);
    assert_eq!(reader.read_scene(folder, id).unwrap().text.trim(), "Recovered letter");
    assert_eq!(fs::read(restored).unwrap(), original);
    assert_eq!(f.sync(), (0, 0, 0));
}

#[test]
fn final_four_opaque_bodies_at_sixteen_rows_do_not_offer_an_empty_next_pass() {
    let f = fixture();
    for n in 0..12 {
        f.message(&format!("cached-{n:02}"), "Saved", "Has a body");
    }
    for n in 0..4 {
        fs::write(f.maildir.join(format!("new/opaque-{n}")),
            b"Subject: Opaque\r\nContent-Type: application/octet-stream\r\n\r\nopaque").unwrap();
    }
    assert_eq!(f.sync(), (16, 0, 0));
    assert_eq!(body_count(&f.profile), 12);
    body_only(&f, c"DELETE FROM maildir_bodies WHERE id<0");
    assert_eq!(f.sync_outcome(), Outcome::Synced { added: 0, updated: 0, removed: 0 });
    assert_eq!(tracking(&f.profile), None);
    assert_eq!(body_count(&f.profile), 12);
}

#[test]
fn a_full_sixteen_row_window_finishes_when_reconciliation_removed_the_tail() {
    let f = fixture();
    for n in 0..20 {
        f.message(&format!("cached-{n:02}"), "Saved", "Has a body");
    }
    assert_eq!(f.sync(), (20, 0, 0));
    fs::remove_file(f.maildir.join("new/cached-05")).unwrap(); // A hole within the first window.
    assert_eq!(f.sync(), (0, 0, 1));
    body_only(&f, c"DELETE FROM maildir_bodies WHERE id<0");
    for n in 17..20 { // Includes the original high-water ID, 20.
        fs::remove_file(f.maildir.join(format!("new/cached-{n:02}"))).unwrap();
    }
    assert_eq!(f.sync_outcome(), Outcome::Synced { added: 0, updated: 0, removed: 3 });
    assert_eq!(tracking(&f.profile), None);
    assert_eq!(body_count(&f.profile), 16);
}
