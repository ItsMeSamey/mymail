// A real App restart, canonical mirror and synthetic Maildir; never a provider or a watcher.
use super::Fixture;
use crate::{App, sync::{self, Outcome, sqlite::Db}};
use std::fs;

fn empty_pass() -> Outcome { Outcome::Synced { added: 0, updated: 0, removed: 0 } }

#[test]
fn failed_first_scan_survives_restart_and_empty_commit_ends_retry_without_another_scan() {
    let f = Fixture::new();
    assert!(App::open(&f.profile).first_scan_target().is_none());
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    let cur = f.maildir.join("cur");
    let offline = f.root.join("offline-cur");
    fs::rename(&cur, &offline).unwrap();
    assert!(sync::run_pending(&f.profile).is_err());
    let before = fs::read(&f.profile).unwrap();
    let mut app = App::open(&f.profile);
    assert!(app.maildir_first_scan_pending() && app.messages.is_empty());
    assert!(app.status.is_empty());
    let stale = app.first_scan_target().unwrap();
    assert!(sync::retry_first_maildir_scan(&f.profile, &stale).is_err());
    assert_eq!(fs::read(&f.profile).unwrap(), before);
    fs::rename(&offline, &cur).unwrap();
    assert_eq!(sync::run_automatic(&f.profile).unwrap(), empty_pass());
    fs::rename(&cur, &offline).unwrap();
    assert_eq!(sync::retry_first_maildir_scan(&f.profile, &stale).unwrap(), empty_pass());
    app.reload();
    assert!(!app.maildir_first_scan_pending() && app.messages.is_empty());
    assert_eq!(app.status, crate::AppStatus::EmptyMessages);
    assert!(App::open(&f.profile).first_scan_target().is_none());
}

#[test]
fn bound_retry_neither_adopts_another_file_nor_scans_a_changed_registration() {
    let f = Fixture::new();
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    let target = App::open(&f.profile).first_scan_target().unwrap();
    // Same source, identical registration and IDs, different live profile handle.
    let other = f.root.join("other.sqlite");
    sync::configure_maildir(&other, &f.maildir).unwrap();
    assert!(sync::retry_first_maildir_scan(&other, &target).is_err());
    assert!(App::open(&other).maildir_first_scan_pending());
    // Conversely the same inode cannot authorize a different stored source.
    let g = Fixture::new();
    let db = Db::open(&f.profile).unwrap();
    let q = db.prepare(c"UPDATE mirror SET source=?1").unwrap();
    q.bind_blob(1, &super::super::path_bytes(&g.maildir)).unwrap();
    assert!(!q.row().unwrap());
    drop(q);
    g.message("new-mail", "Other mail", "Body");
    assert!(sync::retry_first_maildir_scan(&f.profile, &target).is_err());
    let current = App::open(&f.profile);
    assert!(current.messages.is_empty() && current.maildir_first_scan_pending());
    assert_eq!(sync::retry_first_maildir_scan(&f.profile, &current.first_scan_target().unwrap()).unwrap(),
        Outcome::Synced { added: 1, updated: 0, removed: 0 });
    let cached = App::open(&f.profile);
    assert_eq!(cached.messages[0].1, "Other mail");
    fs::rename(&g.maildir, g.root.join("offline")).unwrap();
    assert!(sync::run_pending(&f.profile).is_err());
    assert!(!App::open(&f.profile).maildir_first_scan_pending());
}

#[test]
fn legacy_registered_empty_is_unknown_not_pending_and_read_does_not_upgrade() {
    let f = Fixture::new();
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    let db = Db::open(&f.profile).unwrap();
    db.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending; PRAGMA user_version=9; COMMIT")).unwrap();
    let before = fs::read(&f.profile).unwrap();
    assert!(App::open(&f.profile).first_scan_target().is_none());
    assert_eq!(before, fs::read(&f.profile).unwrap());
    assert_eq!(sync::run_pending(&f.profile).unwrap(), empty_pass());
    assert_eq!(before, fs::read(&f.profile).unwrap());
    let version = db.prepare(c"PRAGMA user_version").unwrap();
    assert!(version.row().unwrap());
    assert_eq!(version.integer(0), 9);
}

#[test]
fn publication_failure_rolls_back_both_imported_mail_and_first_scan_marker() {
    let f = Fixture::new();
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    let path = f.maildir.join("new/letter");
    fs::write(&path,b"From: fixture@example.invalid\r\nSubject: Published once\r\nDate: Fri, 2 Jan 1970 00:00:00 GMT\r\n\r\nTest body").unwrap();
    {
        let db = super::super::writer(&f.profile, &f.maildir, sync::Refresh::Manual).unwrap();
        db.exec(c"CREATE TEMP TRIGGER fail_first AFTER UPDATE OF first_scan_pending ON main.mirror
            BEGIN SELECT RAISE(ABORT,'fixture fails after metadata and body'); END").unwrap();
        let entries = sync::maildir::scan(&f.maildir).unwrap();
        assert!(super::super::synchronize(&db, &entries, sync::Refresh::Manual, None).is_err());
        let q = db.prepare(c"SELECT m.subject,r.sent_ms FROM maildir_messages m JOIN maildir_reply r ON r.id=m.id").unwrap();
        assert!(q.row().unwrap());
        assert_eq!(q.bytes(0).unwrap(), b"Published once");
        assert_eq!(q.integer(1), 86_400_000);
    }
    let db = Db::open_readonly(&f.profile).unwrap();
    let q = db.prepare(c"SELECT 1 FROM maildir_reply").unwrap();
    assert!(!q.row().unwrap()); // The date and route rolled back with the failed first publication.
    drop(q);
    drop(db);
    let app = App::open(&f.profile);
    assert!(app.maildir_first_scan_pending() && app.messages.is_empty());
    let target = app.first_scan_target().unwrap();
    assert_eq!(sync::retry_first_maildir_scan(&f.profile, &target).unwrap(),
        Outcome::Synced { added: 1, updated: 0, removed: 0 });
    fs::remove_file(path).unwrap();
    assert_eq!(sync::retry_first_maildir_scan(&f.profile, &target).unwrap(), empty_pass());
    let app = App::open(&f.profile);
    assert_eq!(app.messages.len(), 1);
    assert!(!app.maildir_first_scan_pending());
}

#[test]
fn customized_layout_cannot_offer_or_apply_a_first_scan() {
    let f = Fixture::new();
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    let original = App::open(&f.profile).first_scan_target().unwrap();
    Db::open(&f.profile).unwrap().exec(c"ALTER TABLE mirror ADD COLUMN custom TEXT").unwrap();
    let before = fs::read(&f.profile).unwrap();
    assert!(App::open(&f.profile).first_scan_target().is_none());
    assert!(sync::retry_first_maildir_scan(&f.profile, &original).is_err());
    assert_eq!(before, fs::read(&f.profile).unwrap());
}
