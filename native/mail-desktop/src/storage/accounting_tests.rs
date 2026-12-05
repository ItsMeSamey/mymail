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
    assert_eq!(measure(Some(&f.0.join("custom.db"))), Usage { database: Amount::Measured(11), wal: Amount::Measured(13), shm: Amount::Measured(17), journal: Amount::Measured(19) });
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
    assert_eq!(measure(Some(&db)), Usage {database:Amount::Empty, wal:Amount::Error(ErrorKind::InvalidData), shm:Amount::Empty, journal:Amount::Empty});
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
        database: Amount::Empty, wal: Amount::Measured(5), shm: Amount::Empty, journal: Amount::Measured(7),
    });
}
