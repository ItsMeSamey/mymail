// The real chooser handoff uses temporary Maildirs and original SQLite registration.
use super::Fixture;
use crate::{sync::{self, sqlite::Db, Outcome}, App};
use std::fs;

fn applied(added: usize) -> Outcome { Outcome::Synced { added, updated: 0, removed: 0 } }

#[test]
fn fresh_handoff_is_local_and_reselection_refreshes_the_existing_source() {
    let f = Fixture::new();
    f.message("first", "First", "Body");
    let first = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| {
        let chosen = chosen.unwrap();
        assert!(chosen.is_current(&f.profile));
        chosen.scan(&f.profile)
    }).unwrap_or_else(|e| panic!("{}", e.message));
    assert_eq!(first, applied(1));
    let original = App::open(&f.profile).messages[0].0;
    f.message("second", "Second", "Body");
    let again = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| chosen.unwrap().scan(&f.profile))
        .unwrap_or_else(|e| panic!("{}", e.message));
    assert_eq!(again, applied(1));
    let rows = App::open(&f.profile).messages;
    assert_eq!(rows.len(), 2);
    assert!(rows.iter().any(|row| row.0 == original && row.1 == "First"));
}

#[test]
fn completing_a_new_registration_elsewhere_does_not_cause_a_second_scan() {
    let f = Fixture::new();
    let result = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| {
        assert_eq!(sync::run_automatic(&f.profile)?, applied(0));
        f.message("arrived", "After published snapshot", "Body");
        chosen.unwrap().scan(&f.profile)
    }).unwrap_or_else(|e| panic!("{}", e.message));
    assert_eq!(result, applied(0));
    assert!(App::open(&f.profile).messages.is_empty());
}

#[test]
fn replacement_even_for_the_same_source_is_not_the_file_published_by_the_picker() {
    let f = Fixture::new();
    f.message("one", "Retained source", "Body");
    let other = f.root.join("other.db");
    sync::configure_maildir(&other, &f.maildir).unwrap();
    let error = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| {
        let chosen = chosen.unwrap();
        fs::rename(&f.profile, f.root.join("actual-registration.db")).unwrap();
        fs::rename(&other, &f.profile).unwrap();
        assert!(!chosen.is_current(&f.profile));
        chosen.scan(&f.profile)
    }).unwrap_err();
    assert!(!error.maildir_registered);
    let replacement = App::open(&f.profile);
    assert!(replacement.messages.is_empty() && replacement.maildir_first_scan_pending());
}

#[test]
fn legacy_reselection_preserves_ids_and_rejects_same_file_retargeting() {
    let f = Fixture::new();
    let other = Fixture::new();
    f.message("prior", "Prior", "Body");
    other.message("foreign", "Foreign mail", "No");
    sync::configure_maildir(&f.profile, &f.maildir).unwrap();
    assert_eq!(sync::run_pending(&f.profile).unwrap(), applied(1));
    let id = App::open(&f.profile).messages[0].0;
    Db::open(&f.profile).unwrap().exec(crate::tests::pre_forward_maildir!("BEGIN;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending;
        ALTER TABLE maildir_messages DROP COLUMN has_attachments; PRAGMA user_version=8; COMMIT")).unwrap();
    let preserved = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| chosen.unwrap().scan(&f.profile))
        .unwrap_or_else(|e| panic!("{}", e.message));
    assert_eq!(preserved, applied(0));
    assert_eq!(App::open(&f.profile).messages[0].0, id);
    let error = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| {
        let db = Db::open(&f.profile)?;
        let version = db.prepare(c"PRAGMA user_version")?;
        assert!(version.row()?);
        assert_eq!(version.integer(0), 9);
        drop(version);
        let write = db.prepare(c"UPDATE mirror SET source=?1")?;
        write.bind_blob(1, &super::super::path_bytes(&other.maildir))?;
        assert!(!write.row()?);
        drop(write);
        drop(db);
        let chosen = chosen.unwrap();
        assert!(!chosen.is_current(&f.profile));
        chosen.scan(&f.profile)
    }).unwrap_err();
    assert!(!error.maildir_registered);
    let rows = App::open(&f.profile).messages;
    assert_eq!(rows.len(), 1);
    assert_eq!((rows[0].0, rows[0].1.as_str()), (id, "Prior"));
}

#[test]
fn ordinary_failure_retains_recovery_only_for_the_original_registration() {
    let f = Fixture::new();
    let result = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| {
        fs::rename(f.maildir.join("cur"), f.root.join("offline-cur")).unwrap();
        chosen.unwrap().scan(&f.profile)
    });
    assert!(result.unwrap_err().maildir_registered);
    assert!(App::open(&f.profile).maildir_first_scan_pending());
    let rejected = sync::refresh_selected(&f.profile, Some(&f.maildir), |_| -> Result<(), String> {
        panic!("invalid picker result dispatched a scan")
    }).unwrap_err();
    assert!(!rejected.maildir_registered);
    assert!(sync::refresh_selected(&f.profile, None, |chosen| { assert!(chosen.is_none()); Ok(()) }).is_ok());
}

#[test]
fn losing_publication_releases_its_private_staging_file_and_leaves_the_winner_intact() {
    let f = Fixture::new();
    let winner = Fixture::new();
    let lost = Db::publish_new_with(&f.profile, std::sync::Arc::new, |db, stage, file| {
        assert!(db.matches_selected_file(file, stage));
        super::super::initialize_registration(db, &f.maildir)?;
        // A second successful publication is the only new profile visible under this name.
        sync::configure_maildir(&f.profile, &winner.maildir)
    }).unwrap();
    assert!(lost.is_none());
    assert_eq!(sync::source_path(&f.profile).unwrap(), Some(winner.maildir.canonicalize().unwrap()));
    assert!(!fs::read_dir(&f.root).unwrap().any(|e| e.unwrap().file_name().to_string_lossy().starts_with(".mail-register-")));
    assert!(sync::configure_maildir(&f.profile, &f.maildir).is_err());
}

#[test]
fn unrelated_replacement_after_scan_cannot_turn_success_into_permission_to_reload() {
    let f = Fixture::new();
    let result = sync::refresh_selected(&f.profile, Some(&f.maildir), |chosen| {
        let result = chosen.unwrap().scan(&f.profile)?;
        fs::rename(&f.profile, f.root.join("completed.db")).unwrap();
        fs::write(&f.profile, b"unrelated replacement").unwrap();
        Ok(result)
    });
    assert!(!result.unwrap_err().maildir_registered);
    assert_eq!(fs::read(&f.profile).unwrap(), b"unrelated replacement");
}
