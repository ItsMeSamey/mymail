//! Read only the scanned file; never decode or retain a partial body.
use super::{
    maildir::{timestamp, Entry},
    message,
};
use std::{
    fs::{self, File, Metadata, OpenOptions},
    io::{BufRead, BufReader, Read},
};

const WHOLE_MESSAGE: u64 = 1 << 20;
const HEADER_LIMIT: u64 = 64 << 10;
const CHANGED: &str = "Maildir message changed during sync.";

fn check(meta: &Metadata, entry: &Entry) -> Result<(), String> {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        if meta.file_attributes() & 0x400 != 0 {
            return Err(CHANGED.into());
        }
    }
    let modified = meta.modified().and_then(timestamp).map_err(|_| CHANGED)?;
    if !meta.is_file()
        || meta.len() != entry.bytes
        || modified != (entry.modified, entry.modified_nanos)
    {
        return Err(CHANGED.into());
    }
    Ok(())
}

fn open(entry: &Entry) -> Result<File, String> {
    let mut opts = OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        // Linux UAPI O_NOFOLLOW | O_NONBLOCK. The ABI differs across architectures.
        let nofollow = if cfg!(any(
            target_arch = "arm",
            target_arch = "aarch64",
            target_arch = "powerpc",
            target_arch = "powerpc64",
            target_arch = "m68k"
        )) {
            0x8000
        } else {
            0x20000
        };
        let nonblock = if cfg!(any(
            target_arch = "mips",
            target_arch = "mips64",
            target_arch = "mips32r6",
            target_arch = "mips64r6"
        )) {
            0x80
        } else if cfg!(any(target_arch = "sparc", target_arch = "sparc64")) {
            0x4000
        } else {
            0x800
        };
        opts.custom_flags(nofollow | nonblock);
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        opts.custom_flags(0x0020_0000); // FILE_FLAG_OPEN_REPARSE_POINT
    }
    opts.open(&entry.path)
        .map_err(|_| "Cannot open scanned Maildir message.".into())
}

fn read(entry: &Entry) -> Result<Vec<u8>, String> {
    let mut file = open(entry)?;
    let opened = file.metadata().map_err(|_| CHANGED)?;
    check(&opened, entry)?;
    let mut bytes = Vec::new();
    if entry.bytes <= WHOLE_MESSAGE {
        bytes.resize(entry.bytes as usize, 0);
        file.read_exact(&mut bytes).map_err(|_| CHANGED)?;
    } else {
        // Typical headers span a single buffered read; don't walk a large attachment.
        let mut reader = BufReader::new((&mut file).take(HEADER_LIMIT));
        loop {
            let start = bytes.len();
            if reader.read_until(b'\n', &mut bytes).map_err(|_| CHANGED)? == 0 {
                break;
            }
            if matches!(&bytes[start..], b"\n" | b"\r\n") {
                break;
            }
        }
    }
    check(&file.metadata().map_err(|_| CHANGED)?, entry)?;
    let current = fs::symlink_metadata(&entry.path).map_err(|_| CHANGED)?;
    check(&current, entry)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if (opened.dev(), opened.ino()) != (current.dev(), current.ino()) {
            return Err(CHANGED.into());
        }
    }
    Ok(bytes)
}

pub(super) fn parsed(entry: &Entry) -> Result<message::Parsed, String> {
    let mut result = message::parse(&read(entry)?);
    if entry.bytes > WHOLE_MESSAGE {
        result.text = None;
        result.html = None;
    }
    Ok(result)
}

/// A repair pass only needs the body projection. Don't open oversized entries
/// or interpret old From labels as structured addresses.
pub(super) fn body(entry: &Entry) -> Result<Option<(bool, String)>, String> {
    if entry.bytes > WHOLE_MESSAGE {
        return Ok(None);
    }
    Ok(message::project(&read(entry)?))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn oversized_mail_keeps_only_header_and_rejects_stale_source() {
        struct Fixture(std::path::PathBuf);
        impl Drop for Fixture {
            fn drop(&mut self) {
                let _ = fs::remove_dir_all(&self.0);
            }
        }
        let base = std::env::temp_dir();
        let dir = (0..)
            .find_map(|id| {
                let p = base.join(format!("maildir-read-{}-{id}", std::process::id()));
                match fs::create_dir(&p) {
                    Ok(()) => Some(Fixture(p)),
                    Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => None,
                    Err(e) => panic!("creating synthetic directory: {e}"),
                }
            })
            .unwrap();
        for n in ["new", "cur"] {
            fs::create_dir(dir.0.join(n)).unwrap();
        }
        let path = dir.0.join("new/f");
        let mut f = File::create(&path).unwrap();
        f.write_all(b"Subject: Big\r\n\r\nDo not show truncated text.")
            .unwrap();
        f.set_len(WHOLE_MESSAGE + 1).unwrap();
        drop(f);
        let mut entry = crate::sync::maildir::scan(&dir.0).unwrap().pop().unwrap();
        let m = parsed(&entry).unwrap();
        assert_eq!(m.subject, "Big");
        assert!(m.text.is_none());
        entry.modified_nanos ^= 1;
        assert!(parsed(&entry).is_err());
        #[cfg(unix)]
        {
            entry.modified_nanos ^= 1;
            let other = dir.0.join("other");
            fs::rename(&path, &other).unwrap();
            std::os::unix::fs::symlink(other, &path).unwrap();
            assert!(parsed(&entry).is_err());
        }
    }
}
