//! Read only the scanned file; never decode or retain a partial body.
use super::{
    maildir::{timestamp, Entry},
    message,
};
use std::{
    fs::{self, File, Metadata, OpenOptions},
    io::{BufRead, BufReader, Read},
};

pub(super) const WHOLE_MESSAGE: u64 = 1 << 20;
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

fn open(path: &std::path::Path) -> Result<File, String> {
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
    opts.open(path)
        .map_err(|_| "Cannot open scanned Maildir message.".into())
}

fn read(entry: &Entry) -> Result<Vec<u8>, String> {
    let path = entry.path();
    let mut file = open(&path)?;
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
    let current = fs::symlink_metadata(&path).map_err(|_| CHANGED)?;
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

pub(super) struct ReplyRoute {
    pub address: String, pub count: usize, pub target: Option<mail_backend::draft::ReplyTarget>, pub sent_ms: Option<i64>,
}

pub(super) struct Ingest {
    pub message: message::Parsed,
    pub inbox_excerpt: Option<String>,
    pub reply: Option<ReplyRoute>,
    pub cids: Vec<message::InlineCidPart>,
    pub forward: Option<Vec<u8>>,
    pub recipients: Option<Vec<u8>>,
}

pub(super) fn parsed_with_reply(entry: &Entry, version: i64, store_excerpt: bool) -> Result<Ingest, String>
{
    let bytes = read(entry)?;
    let complete = entry.bytes <= WHOLE_MESSAGE;
    let mut budget = 1024 * 1024;
    let mut inbox = (store_excerpt && complete).then(|| message::prepare_inbox(&bytes, &mut budget));
    let (result, parts) = if complete {
        message::parse_maildir_cached(&bytes, inbox.as_mut())
    } else {
        // Only the bounded root-header prefix was read: never persist a partial
        // body or any MIME resources of an incomplete source.
        let mut parsed = message::parse(&bytes);
        parsed.text = None;
        parsed.html = None;
        (parsed, Vec::new())
    };
    let route = crate::sync::maildir_import_reply(&bytes, version >= 14).map(|(address, target, count)| {
        // Only publish an instant alongside an original renderable body. A later
        // body repair or an oversized header prefix does not establish this pair.
        let sent_ms = if version >= 11 && (result.text.is_some() || result.html.is_some()) {
            crate::sync::message_date::header_date_ms(&bytes)
        } else { None };
        ReplyRoute { address, count, target, sent_ms }
    });
    let recipients = if version >= 12 && (result.text.is_some() || result.html.is_some()) {
        message::recipient_headers(&bytes)
    } else { None };
    let forward = if version >= 13 && result.attachment_presence == Some(false) {
        result.text.as_ref().and_then(|body| crate::store::ForwardSource::maildir_headers(&bytes, body.as_bytes()))
    } else { None };
    let inbox_excerpt = inbox.map(|entry| entry.excerpt);
    Ok(Ingest { message: result, inbox_excerpt, reply: route, cids: parts, recipients, forward })
}

pub(super) enum Historical {
    Verified(message::Parsed, Option<String>),
    BodyOnly(bool, String),
    Unavailable,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum RepairSource { MissingBody, MissingReply, Announcement }

fn historical_projection(bytes: &[u8], source: RepairSource) -> Historical {
    let announcement = if source == RepairSource::Announcement {
        let Some(address) = message::announcement_reply(bytes) else { return Historical::Unavailable; };
        Some(address)
    } else { None };
    let message = message::parse_historical(bytes);
    if message.text.is_some() || message.html.is_some() {
        let reply = announcement.or_else(|| message::direct_reply(bytes, true));
        return Historical::Verified(message, reply);
    }
    // A malformed envelope can coexist with valid MIME. Recover its body,
    // never a reply address, and only when a body is actually missing.
    if source == RepairSource::MissingBody {
        if let Some((html, body)) = message::project(bytes) {
            return Historical::BodyOnly(html, body);
        }
    }
    Historical::Unavailable
}

pub(super) fn historical(entry: &Entry, source: RepairSource) -> Result<Historical, String> {
    if entry.bytes > WHOLE_MESSAGE {
        return Ok(Historical::Unavailable);
    }
    Ok(historical_projection(&read(entry)?, source))
}

#[cfg(test)]
pub(super) fn parsed(entry: &Entry) -> Result<message::Parsed, String> {
    parsed_with_reply(entry, 0, false).map(|ingest| ingest.message)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn malformed_subject_does_not_discard_a_repairable_body_or_supply_a_reply() {
        let raw = b"From: author@example.invalid\r\nReply-To: reply@example.invalid\r\nSubject: invalid \xff\r\nContent-Type: text/plain\r\n\r\nReadable";
        assert!(matches!(historical_projection(raw, RepairSource::MissingBody), Historical::BodyOnly(false, s) if s == "Readable"));
        assert!(matches!(historical_projection(raw, RepairSource::MissingReply), Historical::Unavailable));
    }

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
