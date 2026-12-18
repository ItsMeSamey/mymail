use super::*;
use std::{path::PathBuf, sync::atomic::{AtomicU64, Ordering}};

struct Fixture(PathBuf);
impl Fixture {
    fn new() -> Self {
        static ID: AtomicU64 = AtomicU64::new(0);
        loop {
            let path = std::env::temp_dir().join(format!("mail-accounting-{}-{}", std::process::id(), ID.fetch_add(1, Ordering::Relaxed)));
            match fs::create_dir(&path) {
                Ok(()) => return Self(path),
                Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("fixture: {e}"),
            }
        }
    }
}
impl Drop for Fixture {
    fn drop(&mut self) { fs::remove_dir_all(&self.0).unwrap(); }
}

#[test]
fn selected_profile_only() {
    let f = Fixture::new();
    for (name,len) in [("custom.db",11), ("custom.db-wal",13), ("custom.db-shm",17), ("custom.db-journal",19), ("other.db",23)] {
        fs::write(f.0.join(name), vec![0;len]).unwrap();
    }
    for name in ["drafts/local.sqlite3", "Maildir/new/mail", "cache/unowned"] {
        let p = f.0.join(name);
        fs::create_dir_all(p.parent().unwrap()).unwrap();
        fs::write(p, [0;31]).unwrap();
    }
    assert_eq!(measure(Some(&f.0.join("custom.db"))), Usage { database: Amount::Measured(11), wal: Amount::Measured(13), shm: Amount::Measured(17), journal: Amount::Measured(19), external: Amount::Empty });
}
#[test]
fn absent_unknown_and_invalid_are_distinct() {
    let f = Fixture::new();
    assert_eq!(measure(None), Usage::uniform(Amount::Unknown));
    assert_eq!(measure(Some(&f.0.join("not-created/mail.db"))), Usage::uniform(Amount::Empty));
    assert_eq!(fs::read_dir(&f.0).unwrap().count(), 0);
    let db = f.0.join("mail.db");
    fs::write(&db, []).unwrap();
    fs::create_dir(f.0.join("mail.db-wal")).unwrap();
    assert_eq!(measure(Some(&db)), Usage {database:Amount::Empty, wal:Amount::Error(ErrorKind::InvalidData), shm:Amount::Empty, journal:Amount::Empty, external:Amount::Empty});
    assert_eq!(measure(Some(&f.0)), Usage::uniform(Amount::Error(ErrorKind::InvalidData)));
}
#[cfg(unix)]
#[test]
fn rejects_redirected_files_directories_and_non_unicode_is_preserved() {
    use std::os::unix::{ffi::OsStrExt, fs::symlink};
    let f = Fixture::new();
    let db = f.0.join(std::ffi::OsStr::from_bytes(b"mail-\xff"));
    fs::write(&db, [42;7]).unwrap();
    symlink(&db, f.0.join(std::ffi::OsStr::from_bytes(b"mail-\xff-wal"))).unwrap();
    let usage = measure(Some(&db));
    assert_eq!(usage.database, Amount::Measured(7));
    assert_eq!(usage.wal, Amount::Error(ErrorKind::InvalidData));
    symlink(&db, f.0.join("db-link")).unwrap();
    symlink(&f.0, f.0.join("dir-link")).unwrap();
    for p in ["db-link", "dir-link/missing"] {
        assert_eq!(measure(Some(&f.0.join(p))), Usage::uniform(Amount::Error(ErrorKind::InvalidData)));
    }
}

#[test]
fn orphan_sidecars_are_not_selected_database_bytes() {
    let f = Fixture::new();
    let db = f.0.join("mail.db");
    fs::write(f.0.join("mail.db-wal"), [0; 5]).unwrap();
    fs::write(f.0.join("mail.db-journal"), [0; 7]).unwrap();
    assert_eq!(measure(Some(&db)), Usage::uniform(Amount::Empty));
    assert!(!db.exists());
    fs::write(&db, []).unwrap();
    assert_eq!(measure(Some(&db)), Usage {
        database: Amount::Empty, wal: Amount::Measured(5), shm: Amount::Empty, journal: Amount::Measured(7), external: Amount::Empty,
    });
}

#[test]
fn external_parts_require_a_selected_main_and_exact_direct_positive_ids() {
    let f = Fixture::new();
    let db = f.0.join("selected.db");
    let dir = f.0.join("selected.db_att");
    fs::create_dir_all(dir.join("5")).unwrap();
    for name in ["0", "01", "-2", "+3", "4.tmp", "5/6", "9223372036854775808", "١"] {
        fs::write(dir.join(name), [0; 31]).unwrap();
    }
    fs::write(dir.join("9223372036854775807"), [0; 13]).unwrap();
    fs::write(dir.join("1"), [0; 7]).unwrap();
    fs::write(dir.join("2"), []).unwrap();
    assert_eq!(measure(Some(&db)), Usage::uniform(Amount::Empty));
    fs::write(&db, []).unwrap();
    assert_eq!(measure(Some(&db)).external, Amount::Measured(20));
}

#[test]
fn identity_priority_covers_both_sqlite_families_and_all_numeric_parts() {
    let f = Fixture::new();
    let db = f.0.join("selected.db");
    let draft = f.0.join("draft.db");
    let dir = f.0.join("selected.db_att");
    fs::create_dir(&dir).unwrap();
    fs::write(&db, [0; 11]).unwrap();
    fs::write(&draft, [0; 13]).unwrap();
    fs::write(f.0.join("selected.db-wal"), [0; 17]).unwrap();
    fs::write(f.0.join("draft.db-shm"), [0; 19]).unwrap();
    fs::hard_link(&db, f.0.join("selected.db-journal")).unwrap();
    fs::hard_link(f.0.join("selected.db-wal"), f.0.join("draft.db-wal")).unwrap();
    for (n, src) in ["selected.db", "draft.db", "selected.db-wal", "draft.db-shm"].iter().enumerate() {
        fs::hard_link(f.0.join(src), dir.join((n + 1).to_string())).unwrap();
    }
    fs::write(dir.join("5"), [0; 23]).unwrap();
    fs::hard_link(dir.join("5"), dir.join("6")).unwrap();
    // A malformed pseudo part directory must not be inspected for drafts.
    fs::write(f.0.join("draft.db_att"), [0; 29]).unwrap();
    let (usage, shared) = measure_scoped(Some(&db), Some(&draft));
    assert_eq!(usage, Usage { database: Amount::Measured(11), wal: Amount::Measured(17),
        shm: Amount::Empty, journal: Amount::Empty, external: Amount::Measured(23) });
    assert_eq!(shared.unwrap(), Usage { database: Amount::Measured(13), wal: Amount::Empty,
        shm: Amount::Measured(19), journal: Amount::Empty, external: Amount::Empty });

    fs::remove_file(&draft).unwrap();
    fs::hard_link(&db, &draft).unwrap();
    let (alias, shared) = measure_scoped(Some(&db), Some(&draft));
    assert_eq!(shared, None);
    assert_eq!(alias.external, Amount::Empty);
}

#[test]
fn chunks_continue_through_eof_without_losing_totals_or_shared_identities() {
    use std::cell::Cell;
    let f = Fixture::new();
    let dir = &f.0;
    fs::write(dir.join("1"), [0; 17]).unwrap();
    fs::hard_link(dir.join("1"), dir.join("2")).unwrap();
    fs::write(dir.join("3"), [0; 23]).unwrap();
    for i in 0..9 { fs::write(dir.join(format!("ignored-{i}")), []).unwrap(); }
    let checkpoints = Cell::new(0);
    let result = parts::measure::<2>(dir, &mut Seen::new(), &|| {
        checkpoints.set(checkpoints.get() + 1);
        false
    });
    assert_eq!(result, Some(Amount::Measured(40)));
    assert!(checkpoints.get() >= 6); // even irrelevant entries count toward each chunk
}

#[test]
fn retiring_a_chunked_scan_drops_the_iterator_without_a_partial_amount() {
    let f = Fixture::new();
    let dir = f.0.join("parts");
    fs::create_dir(&dir).unwrap();
    for i in 1..=7 {
        let p = dir.join(i.to_string());
        fs::write(&p, [0; 5]).unwrap();
        fs::hard_link(&p, f.0.join(i.to_string())).unwrap();
    }
    // Seven distinct nonzero hardlinked parts make the retained key count an
    // order-independent witness that only the first two were inspected.
    let mut seen = Seen::new();
    let started = std::cell::Cell::new(false);
    let amount = parts::measure::<2>(&dir, &mut seen, &|| started.replace(true));
    assert_eq!(amount, None);
    assert_eq!(seen.len(), 2);
    assert_eq!(parts::measure::<2>(&dir, &mut Seen::new(), &|| false), Some(Amount::Measured(35)));
    assert_eq!(measure_scoped_while(None, None, &|| true), None);
}

#[test]
fn malformed_part_root_only_affects_external_bytes() {
    let f = Fixture::new();
    let db = f.0.join("selected");
    fs::write(&db, [0; 7]).unwrap();
    fs::write(f.0.join("selected_att"), []).unwrap();
    let usage = measure(Some(&db));
    assert_eq!(usage.database, Amount::Measured(7));
    assert_eq!(usage.external, Amount::Error(ErrorKind::InvalidData));
}

#[cfg(unix)]
#[test]
fn external_root_and_parts_preserve_native_names_without_following_links() {
    use std::{ffi::OsStr, os::unix::{ffi::OsStrExt, fs::symlink}};
    let f = Fixture::new();
    let db = f.0.join(OsStr::from_bytes(b"db-\xff"));
    let dir = f.0.join(OsStr::from_bytes(b"db-\xff_att"));
    fs::write(&db, []).unwrap();
    let other = f.0.join("unrelated");
    fs::create_dir(&other).unwrap();
    fs::write(other.join("1"), [0; 31]).unwrap();
    symlink(&other, &dir).unwrap();
    assert_eq!(measure(Some(&db)).external, Amount::Error(ErrorKind::InvalidData));
    fs::remove_file(&dir).unwrap();
    fs::create_dir(&dir).unwrap();
    symlink(other.join("1"), dir.join("2")).unwrap();
    symlink(&other, dir.join("3")).unwrap();
    fs::write(dir.join(OsStr::from_bytes(b"7\xff")), [0; 23]).unwrap();
    fs::write(dir.join("1"), [0; 11]).unwrap();
    assert_eq!(measure(Some(&db)).external, Amount::Measured(11));
}

#[test]
fn incomplete_registered_family_never_creates_a_false_profile_total() {
    let f = Fixture::new();
    let (db, drafts) = (f.0.join("mail"), f.0.join("drafts"));
    let dir = f.0.join("mail_att");
    fs::write(&db, [0; 7]).unwrap();
    fs::write(&drafts, [0; 11]).unwrap();
    fs::create_dir(f.0.join("drafts-wal")).unwrap();
    fs::create_dir(&dir).unwrap();
    let read = || measure_scoped(Some(&db), Some(&drafts));
    assert_eq!(read().0.external, Amount::Empty);
    fs::write(dir.join("11"), [0; 13]).unwrap();
    let (usage, shared) = read();
    let shared = shared.unwrap();
    assert_eq!(usage.database, Amount::Measured(7));
    assert_eq!(usage.external, Amount::Unknown);
    assert_eq!(shared.database, Amount::Measured(11));
    assert_eq!(shared.wal, Amount::Error(ErrorKind::InvalidData));
    assert_eq!(shared.external, Amount::Empty);
}
