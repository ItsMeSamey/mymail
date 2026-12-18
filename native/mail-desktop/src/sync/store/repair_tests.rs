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
    db.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; DROP TABLE maildir_cids; DROP TABLE maildir_cid_usage; DROP TABLE maildir_reply; DROP TABLE maildir_repair; PRAGMA user_version=3")).unwrap();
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

fn reports_without_bodies() -> (Fixture, [String; 2]) {
    let f = fixture();
    let raw = ["First", "Second"].map(|name| format!(concat!(
        "Subject: {0}\r\nFrom: Tester <one@example.invalid>\r\n",
        "Content-Type: multipart/report; report-type=delivery-status; boundary=r\r\n\r\n",
        "--r\r\nContent-Type: text/plain\r\n\r\n{0} delivery notice.\r\n",
        "--r\r\nContent-Type: message/delivery-status\r\n\r\nAction: failed\r\n--r--\r\n"), name));
    for (name, message) in ["First", "Second"].iter().zip(&raw) {
        fs::write(f.maildir.join("new").join(name), message).unwrap();
    }
    assert_eq!(f.sync(), (2, 0, 0));
    // Model unreadable projections left by the historical parser after its
    // checkpoint finished. No later sync may manufacture another repair range.
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"INSERT INTO maildir_repair(slot,cursor,ceiling) VALUES(1,0,2)").unwrap();
    assert_eq!(f.sync(), (0, 0, 0));
    assert_eq!(tracking(&f.profile), None);
    db.exec(c"DELETE FROM maildir_bodies; DELETE FROM maildir_reply").unwrap();
    (f, raw)
}

fn target_for(f: &Fixture, name: &str) -> crate::sync::ManualMaildirTarget {
    let mut app = crate::App::open(&f.profile);
    let id = app.messages.iter().find(|r| r.1 == name).unwrap().0;
    app.select_message(id);
    app.manual_refresh_target().unwrap()
}

#[test]
fn explicit_manual_repairs_only_the_open_unchanged_report_after_slot_one() {
    let (f, raw) = reports_without_bodies();
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"CREATE TEMP TABLE old_meta AS SELECT * FROM maildir_messages;
        CREATE TEMP TABLE old_authors AS SELECT * FROM mail_authors").unwrap();
    let selected = target_for(&f, "First");
    assert_eq!(f.sync(), (0, 0, 0)); // Path-only refresh cannot select a row.
    assert_eq!(body_count(&f.profile), 0);
    let run = || crate::sync::run_pending_selected(&f.profile, Some(&selected)).unwrap();
    assert_eq!(run(), Outcome::Synced { added: 0, updated: 1, removed: 0 });
    assert_eq!(run(), Outcome::Synced { added: 0, updated: 0, removed: 0 });
    assert_eq!(tracking(&f.profile), None);
    let (reader, folder) = inbox(&f.profile);
    for (id, name) in reader.messages(folder).unwrap() {
        let scene = reader.read_scene(folder, id);
        if name == "First" { assert_eq!(scene.unwrap().text, "First delivery notice."); }
        else { assert!(scene.is_err()); }
    }
    let q = db.prepare(c"SELECT EXISTS(SELECT * FROM old_meta EXCEPT SELECT * FROM maildir_messages)
        OR EXISTS(SELECT * FROM maildir_messages EXCEPT SELECT * FROM old_meta)
        OR EXISTS(SELECT * FROM old_authors EXCEPT SELECT * FROM mail_authors)
        OR EXISTS(SELECT * FROM mail_authors EXCEPT SELECT * FROM old_authors)
        OR EXISTS(SELECT * FROM maildir_reply)").unwrap();
    assert!(q.row().unwrap());
    assert_eq!(q.integer(0), 0);
    for (name, original) in ["First", "Second"].iter().zip(&raw) {
        assert_eq!(fs::read(f.maildir.join("new").join(name)).unwrap(), original.as_bytes());
    }
}

#[test]
fn a_selected_historical_html_body_recovers_without_redecoding_the_cached_inbox_title() {
    // An older import could retain the original encoded subject but omit the body.
    // Re-reading an HTML hint is a display repair, not a new message or reply target.
    let f = fixture();
    let raw = b"Subject: =?ISO-8859-2?Q?Za=BF=F3=B3=E6?=\r\nContent-Type: text/html\r\n\
        Content-Transfer-Encoding: quoted-printable\r\n\r\n\
        <meta http-equiv=3DContent-Type content=3D\"text/html; charset=3Dwindows-1251\"><p>=CF=E8=F1=FC=EC=EE</p>";
    let source = f.maildir.join("new/letter");
    fs::write(&source, raw).unwrap();
    f.message("other", "Other", "Still readable.");
    assert_eq!(f.sync(), (2, 0, 0));
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"DELETE FROM maildir_bodies WHERE id=(SELECT id FROM maildir_messages WHERE subject='Zażółć');
        UPDATE maildir_messages SET subject='=?ISO-8859-2?Q?Za=BF=F3=B3=E6?=' WHERE subject='Zażółć'").unwrap();

    let mut app = crate::App::open(&f.profile);
    let old_title = "=?ISO-8859-2?Q?Za=BF=F3=B3=E6?=";
    let id = app.messages.iter().find(|r| r.1 == old_title).unwrap().0;
    app.select_message(id);
    let target = app.manual_refresh_target().unwrap();
    assert_eq!(crate::sync::run_pending_selected(&f.profile, Some(&target)).unwrap(),
        Outcome::Synced { added: 0, updated: 1, removed: 0 });
    app.reload();
    assert_eq!(app.message_id, Some(id));
    app.select_message(id);
    assert_eq!(app.body_text(), "Письмо");
    assert!(app.manual_refresh_target().is_none());

    let mut reopened = crate::App::open(&f.profile);
    assert!(reopened.messages.iter().any(|r| r.0 == id && r.1 == old_title));
    reopened.select_message(id);
    assert_eq!(reopened.body_text(), "Письмо"); // The mirror is already UTF-8; do not apply the hint twice.
    assert_eq!(fs::read(source).unwrap(), raw.as_slice());
}

#[test]
fn changed_flags_or_replaced_profile_do_not_authorize_selected_repair() {
    let (f, raw) = reports_without_bodies();
    let stale = target_for(&f, "First");
    let renamed = f.maildir.join("cur/First!2,S");
    fs::rename(f.maildir.join("new/First"), &renamed).unwrap();
    assert_eq!(crate::sync::run_pending_selected(&f.profile, Some(&stale)).unwrap(),
        Outcome::Synced { added: 0, updated: 1, removed: 0 }); // Normal flag reconciliation only.
    assert_eq!(body_count(&f.profile), 0);
    let target = target_for(&f, "First");
    let original_profile = f.root.join("old.db");
    fs::rename(&f.profile, &original_profile).unwrap();
    fs::copy(&original_profile, &f.profile).unwrap(); // All DB rows and registration are identical.
    assert_eq!(crate::sync::run_pending_selected(&f.profile, Some(&target)).unwrap(),
        Outcome::Synced { added: 0, updated: 0, removed: 0 });
    assert_eq!(body_count(&f.profile), 0);
    assert_eq!(body_count(&original_profile), 0);
    assert_eq!(fs::read(renamed).unwrap(), raw[0].as_bytes());
    assert_eq!(fs::read(f.maildir.join("new/Second")).unwrap(), raw[1].as_bytes());
}

#[test]
fn slot_one_admitted_after_capture_takes_precedence_even_if_it_finishes_this_pass() {
    let (f, _) = reports_without_bodies();
    let target = target_for(&f, "First");
    // Only Second remains in the ordinary bounded range; First must not be
    // admitted merely because this transaction retires the checkpoint.
    Db::open(&f.profile).unwrap().exec(c"INSERT INTO maildir_repair(slot,cursor,ceiling)
        SELECT 1,id-1,id FROM maildir_messages WHERE subject='Second'").unwrap();
    assert_eq!(crate::sync::run_pending_selected(&f.profile, Some(&target)).unwrap(),
        Outcome::Synced { added: 0, updated: 1, removed: 0 });
    assert_eq!(tracking(&f.profile), None);
    let (reader, folder) = inbox(&f.profile);
    for (id, name) in reader.messages(folder).unwrap() {
        let scene = reader.read_scene(folder, id);
        if name == "Second" { assert_eq!(scene.unwrap().text, "Second delivery notice."); }
        else { assert!(scene.is_err()); }
    }
}
