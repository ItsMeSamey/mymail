//! Snapshot the committed entries of one standard Maildir without changing flags or files.
use std::fs;
use std::io;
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
    pub key: Vec<u8>,
    pub path: PathBuf,
    pub flags: u8,
    /// Whole seconds since the Unix epoch.
    pub modified: i64,
    /// Fraction of a second added to `modified`, always less than one billion.
    pub modified_nanos: u32,
    pub bytes: u64,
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
pub fn scan(root: &Path) -> io::Result<Vec<Entry>> {
    directory_stamp(root)?;
    // Read new before cur: an ordinary delivery can move from new to cur while
    // scanning. Duplicate detection and directory stamps reject a torn scan.
    let directories = [root.join("new"), root.join("cur")];
    let stamps = [
        directory_stamp(&directories[0])?,
        directory_stamp(&directories[1])?,
    ];
    let mut rows = Vec::new();
    for directory in &directories {
        for item in fs::read_dir(directory)? {
            let item = item?;
            let name = item.file_name();
            let raw = name.as_encoded_bytes();
            if raw.starts_with(b".") {
                continue;
            }
            let path = item.path();
            let metadata = fs::symlink_metadata(&path)?;
            if !metadata.is_file() {
                continue;
            }
            let (key, flags) = filename(raw)?;
            let (modified, modified_nanos) = timestamp(metadata.modified()?)?;
            rows.push(Entry {
                key: key.to_vec(),
                path,
                flags,
                modified,
                modified_nanos,
                bytes: metadata.len(),
            });
        }
    }
    for (directory, stamp) in directories.iter().zip(stamps) {
        if directory_stamp(directory)? != stamp {
            return Err(io::Error::new(
                io::ErrorKind::WouldBlock,
                "Maildir changed during scan",
            ));
        }
    }
    rows.sort_unstable_by(|left, right| left.key.cmp(&right.key));
    if rows.windows(2).any(|pair| pair[0].key == pair[1].key) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "Duplicate Maildir message key",
        ));
    }
    Ok(rows)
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
            (&rows[0].key[..], rows[0].flags, rows[0].bytes),
            (&b"a"[..], 0, 4)
        );
        fs::rename(dir.0.join("new/a"), dir.0.join("cur/a!2,DFPRST")).unwrap();
        let renamed = scan(&dir.0).unwrap();
        assert_eq!(rows[0].key, renamed[0].key);
        assert_eq!(
            renamed[0].flags,
            PASSED | REPLIED | SEEN | TRASHED | DRAFT | FLAGGED
        );
        assert_eq!(filename(b"a:2,S,VendorD").unwrap(), (&b"a"[..], SEEN));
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
    fn exact_non_unicode_keys_and_symlinks() {
        use std::ffi::OsStr;
        use std::os::unix::{ffi::OsStrExt, fs::symlink};
        let dir = Fixture::new();
        fs::write(
            dir.0.join("cur").join(OsStr::from_bytes(b"x\xff:2,S")),
            b"x",
        )
        .unwrap();
        symlink(dir.0.join("tmp"), dir.0.join("new/foreign")).unwrap();
        let rows = scan(&dir.0).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].key, b"x\xff");
        let link = dir.0.join("link");
        symlink(&dir.0, &link).unwrap();
        assert_eq!(scan(&link).unwrap_err().kind(), io::ErrorKind::InvalidInput);
    }
}
