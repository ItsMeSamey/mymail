use super::{redirected, Amount, Seen};
use crate::draft::StorageFileId;
use std::{fs, io, path::Path};

/// A checkpoint bounds entry work, not the latency of an individual filesystem call.
pub(super) const BATCH: usize = 128;

fn is_part_id(name: &[u8]) -> bool {
    const MAX: &[u8] = b"9223372036854775807";
    !name.is_empty() && name[0] != b'0' && name.len() <= MAX.len()
        && name.iter().all(u8::is_ascii_digit) && (name.len() < MAX.len() || name <= MAX)
}

// Ordinary files need no retained identity. In a tree made entirely of distinct
// multiply-linked files, exact one-pass accounting requires one key per identity.
fn first_link(seen: &mut Seen, id: StorageFileId) -> io::Result<bool> {
    if seen.len() == seen.capacity() {
        if seen.contains(&id) { return Ok(false); }
        seen.try_reserve(1).map_err(|_| io::ErrorKind::OutOfMemory)?;
    }
    Ok(seen.insert(id))
}

fn scan<const CHUNK: usize>(dir: &Path, seen: &mut Seen, cancelled: &impl Fn() -> bool)
        -> io::Result<Option<Amount>> {
    assert!(CHUNK != 0);
    if cancelled() { return Ok(None); }
    let start = match fs::symlink_metadata(dir) {
        Ok(meta) => meta,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(Some(Amount::Empty)),
        Err(e) => return Err(e),
    };
    if redirected(&start) || !start.is_dir() { return Err(io::ErrorKind::InvalidData.into()); }
    let stamp = start.modified()?;
    let mut entries = fs::read_dir(dir)?;
    let mut total = 0u64;
    'scan: loop {
        for _ in 0..CHUNK {
            let Some(entry) = entries.next() else { break 'scan };
            let entry = entry?;
            if !is_part_id(entry.file_name().as_encoded_bytes()) { continue; }
            // DirEntry::metadata, unlike fs::metadata, does not follow a symlink.
            let meta = entry.metadata()?;
            if redirected(&meta) || !meta.is_file() || meta.len() == 0 { continue; }
            #[cfg(unix)]
            let linked = if std::os::unix::fs::MetadataExt::nlink(&meta) == 1 { None }
                else { Some(crate::draft::file_id_for_storage(&entry.path(), &meta)?) };
            #[cfg(windows)]
            let linked = crate::draft::part_id_if_linked(&entry.path(), &meta)?;
            if let Some(id) = linked {
                if !first_link(seen, id)? { continue; }
            }
            total = total.checked_add(meta.len()).ok_or(io::ErrorKind::InvalidData)?;
        }
        // Skipped names and zero-length entries consume a work slot too.
        if cancelled() { return Ok(None); }
    }
    let end = fs::symlink_metadata(dir)?;
    if redirected(&end) || !end.is_dir() || end.modified()? != stamp {
        return Err(io::ErrorKind::WouldBlock.into());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if (start.dev(), start.ino()) != (end.dev(), end.ino()) {
            return Err(io::ErrorKind::WouldBlock.into());
        }
    }
    Ok(Some(Amount::bytes(total)))
}

pub(super) fn measure<const CHUNK: usize>(dir: &Path, seen: &mut Seen, cancelled: &impl Fn() -> bool)
        -> Option<Amount> {
    scan::<CHUNK>(dir, seen, cancelled).unwrap_or_else(|e| Some(Amount::Error(e.kind())))
}
