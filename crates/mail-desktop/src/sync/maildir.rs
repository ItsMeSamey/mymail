//! Snapshot the committed entries of one standard Maildir without changing flags or files.
use std::fs;
use std::io;
use std::ffi::OsString;
use std::sync::Arc;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

pub const PASSED: u8 = 1;
pub const REPLIED: u8 = 2;
pub const SEEN: u8 = 4;
pub const TRASHED: u8 = 8;
pub const DRAFT: u8 = 16;
pub const FLAGGED: u8 = 32;

#[derive(Debug)]
pub struct Entry {
    directory: Arc<PathBuf>,
    filename: OsString,
    // Key is an exact native byte prefix; sorting never rebuilds paths.
    key_len: usize,
    pub flags: u8,
    /// Whole seconds since the Unix epoch.
    pub modified: i64,
    /// Fraction of a second added to `modified`, always less than one billion.
    pub modified_nanos: u32,
    pub bytes: u64,
}

impl Entry {
    pub fn key(&self) -> &[u8] {
        &self.filename.as_encoded_bytes()[..self.key_len]
    }

    pub fn path(&self) -> PathBuf {
        self.directory.join(&self.filename)
    }
}

fn filename(name: &[u8]) -> io::Result<(&[u8], u8)> {
    let Some(at) = name.windows(3).rposition(|s| s == b":2," || s == b"!2,") else {
        return Ok((name, 0));
    };
    if at == 0 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Empty Maildir message key",
        ));
    }
    let mut flags = 0;
    for ch in name[at + 3..].iter().take_while(|ch| **ch != b',') {
        flags |= match ch {
            b'P' => PASSED,
            b'R' => REPLIED,
            b'S' => SEEN,
            b'T' => TRASHED,
            b'D' => DRAFT,
            b'F' => FLAGGED,
            _ => 0, // Additional provider flags do not change the message identity.
        };
    }
    Ok((&name[..at], flags))
}

fn directory_stamp(path: &Path) -> io::Result<SystemTime> {
    let metadata = fs::symlink_metadata(path)?;
    if !metadata.is_dir() {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Expected a Maildir directory",
        ));
    }
    metadata.modified()
}

pub fn timestamp(time: SystemTime) -> io::Result<(i64, u32)> {
    let (seconds, nanos) = match time.duration_since(UNIX_EPOCH) {
        Ok(span) => (i128::from(span.as_secs()), span.subsec_nanos()),
        Err(err) => {
            let span = err.duration();
            let whole = -i128::from(span.as_secs());
            match span.subsec_nanos() {
                0 => (whole, 0),
                n => (whole - 1, 1_000_000_000 - n),
            }
        }
    };
    let seconds = i64::try_from(seconds).map_err(|_| {
        io::Error::new(io::ErrorKind::InvalidData, "Maildir timestamp out of range")
    })?;
    Ok((seconds, nanos))
}

/// Returned keys are unique and ordered. A caller may retry a changing mailbox
/// on its next sync; a failed scan never returns a partial inventory.
/// No database locks are held by an ordinary inventory. Keep the directory
/// stamps until its writer reservation has been acquired, not just until the
/// last read_dir item. Directory paths are shared by all their children.
pub(super) struct Snapshot {
    directories: [Arc<PathBuf>; 2],
    stamps: [SystemTime; 2],
    pub(super) entries: Vec<Entry>,
}

impl Snapshot {
    pub(super) fn verify(&self) -> io::Result<()> {
        for (directory, stamp) in self.directories.iter().zip(self.stamps) {
            if directory_stamp(directory)? != stamp {
                return Err(io::Error::new(io::ErrorKind::WouldBlock, "Maildir changed during scan"));
            }
        }
        Ok(())
    }
}

pub fn scan(root: &Path) -> io::Result<Vec<Entry>> {
    Ok(snapshot(root)?.entries)
}

pub(super) fn snapshot(root: &Path) -> io::Result<Snapshot> {
    directory_stamp(root)?;
    // Read new before cur: an ordinary delivery can move from new to cur while
    // scanning. Duplicate detection and directory stamps reject a torn scan.
    let directories = [Arc::new(root.join("new")), Arc::new(root.join("cur"))];
    let stamps = [
        directory_stamp(&directories[0])?,
        directory_stamp(&directories[1])?,
    ];
    let mut rows = Vec::new();
    for directory in &directories {
        let mut path = directory.as_ref().clone();
        for item in fs::read_dir(directory.as_path())? {
            let item = item?;
            let name = item.file_name();
            let raw = name.as_encoded_bytes();
            if raw.starts_with(b".") {
                continue;
            }
            path.push(&name);
            let metadata = fs::symlink_metadata(&path)?;
            path.pop();
            if !metadata.is_file() {
                continue;
            }
            let (key, flags) = filename(raw)?;
            let key_len = key.len();
            let (modified, modified_nanos) = timestamp(metadata.modified()?)?;
            rows.push(Entry {
                directory: Arc::clone(directory),
                filename: name,
                key_len,
                flags,
                modified,
                modified_nanos,
                bytes: metadata.len(),
            });
        }
    }
    rows.sort_unstable_by(|left, right| left.key().cmp(right.key()));
    if rows.windows(2).any(|pair| pair[0].key() == pair[1].key()) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Duplicate Maildir message key",
        ));
    }
    let result = Snapshot { directories, stamps, entries: rows };
    result.verify()?;
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn normalized_timestamp_keeps_precision_on_either_side_of_epoch() {
        use std::time::Duration;
        assert_eq!(timestamp(UNIX_EPOCH).unwrap(), (0, 0));
        assert_eq!(
            timestamp(UNIX_EPOCH - Duration::from_nanos(1)).unwrap(),
            (-1, 999_999_999)
        );
        assert_eq!(
            timestamp(UNIX_EPOCH - Duration::new(4, 0)).unwrap(),
            (-4, 0)
        );
        assert_eq!(
            timestamp(UNIX_EPOCH - Duration::new(4, 123)).unwrap(),
            (-5, 999_999_877)
        );
        assert_eq!(
            timestamp(UNIX_EPOCH + Duration::new(42, 123)).unwrap(),
            (42, 123)
        );
    }
    use std::sync::atomic::{AtomicUsize, Ordering};
    static NEXT: AtomicUsize = AtomicUsize::new(0);
    struct Fixture(PathBuf);
    impl Fixture {
        fn new() -> Self {
            let path = std::env::temp_dir().join(format!(
                "maildir-test-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir(&path).unwrap();
            for child in ["new", "cur", "tmp"] {
                fs::create_dir(path.join(child)).unwrap();
            }
            Self(path)
        }
    }
    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn scanner_reads_subseconds_from_the_filesystem() {
        use std::time::Duration;
        let dir = Fixture::new();
        let message = fs::File::create(dir.0.join("cur/message")).unwrap();
        for nanos in [47, 319] {
            message
                .set_times(fs::FileTimes::new().set_modified(UNIX_EPOCH - Duration::new(1, nanos)))
                .unwrap();
            let row = scan(&dir.0).unwrap().pop().unwrap();
            assert_eq!(
                (row.modified, row.modified_nanos),
                (-2, 1_000_000_000 - nanos)
            );
        }
    }

    #[test]
    fn flags_rename_keeps_identity_and_ignores_partial_deliveries() {
        let dir = Fixture::new();
        for path in ["tmp/x", "new/.partial", "new/a", "new/z"] {
            fs::write(dir.0.join(path), b"body").unwrap();
        }
        let rows = scan(&dir.0).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(
            (rows[0].key(), rows[0].flags, rows[0].bytes),
            (&b"a"[..], 0, 4)
        );
        fs::rename(dir.0.join("new/a"), dir.0.join("cur/a!2,DFPRST")).unwrap();
        let renamed = scan(&dir.0).unwrap();
        assert_eq!(rows[0].key(), renamed[0].key());
        assert_eq!(
            renamed[0].flags,
            PASSED | REPLIED | SEEN | TRASHED | DRAFT | FLAGGED
        );
        assert_eq!(filename(b"a:2,S,VendorD").unwrap(), (&b"a"[..], SEEN));
    }

    #[test]
    fn pending_inventory_checks_the_directories_again_after_waiting() {
        let dir = Fixture::new();
        fs::write(dir.0.join("new/first"), b"a").unwrap();
        fs::write(dir.0.join("new/second"), b"b").unwrap();
        let batch = snapshot(&dir.0).unwrap();
        assert!(Arc::ptr_eq(&batch.entries[0].directory, &batch.entries[1].directory));
        assert_eq!(batch.entries[1].path(), dir.0.join("new/second"));
        fs::rename(dir.0.join("cur"), dir.0.join("withdrawn")).unwrap();
        assert!(batch.verify().is_err());
    }

    #[test]
    fn ambiguous_or_partial_snapshots_fail() {
        let dir = Fixture::new();
        fs::write(dir.0.join("new/key"), b"a").unwrap();
        fs::write(dir.0.join("cur/key!2,S"), b"b").unwrap();
        assert_eq!(scan(&dir.0).unwrap_err().kind(), io::ErrorKind::InvalidData);
        fs::remove_dir_all(dir.0.join("cur")).unwrap();
        assert_eq!(scan(&dir.0).unwrap_err().kind(), io::ErrorKind::NotFound);
    }

    #[cfg(unix)]
    #[test]
    fn scan_sorts_borrowed_filename_prefixes_as_exact_bytes_and_skips_symlinks() {
        use std::ffi::OsStr;
        use std::os::unix::{ffi::OsStrExt, fs::symlink};
        let dir = Fixture::new();
        for (folder, name) in [
            ("new", &b"x\xff0"[..]),
            ("cur", "é!2,F".as_bytes()),
            ("cur", b"x\xff:2,S"),
            ("new", b"x\xfe"),
        ] {
            fs::write(dir.0.join(folder).join(OsStr::from_bytes(name)), b"x").unwrap();
        }
        symlink(dir.0.join("tmp"), dir.0.join("new/foreign")).unwrap();
        let rows = scan(&dir.0).unwrap();
        let expected = [
            (&b"x\xfe"[..], 0),
            (&b"x\xff"[..], SEEN),
            (&b"x\xff0"[..], 0),
            ("é".as_bytes(), FLAGGED),
        ];
        assert_eq!(rows.len(), expected.len());
        for (row, (key, flags)) in rows.iter().zip(expected) {
            assert_eq!((row.key(), row.flags), (key, flags));
            let name = row.filename.as_os_str().as_bytes();
            assert_eq!(row.path().file_name().unwrap().as_bytes(), name);
            assert_eq!(row.key().as_ptr(), name.as_ptr());
        }
        let link = dir.0.join("link");
        symlink(&dir.0, &link).unwrap();
        assert_eq!(scan(&link).unwrap_err().kind(), io::ErrorKind::InvalidInput);
    }
}
