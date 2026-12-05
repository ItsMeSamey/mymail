//! Apparent file lengths for the selected SQLite profile, not reclaimable bytes.
//! A sync mirror is the profile itself. Its external source, shared drafts and
//! unrelated siblings do not belong in this total. No SQLite opens or scans.
use std::{fs, io::ErrorKind, path::Path};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Amount {
    Unknown,
    Empty,
    Measured(u64),
    Error(ErrorKind),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct Usage {
    pub database: Amount,
    pub wal: Amount,
    pub shm: Amount,
    pub journal: Amount,
}

impl Usage {
    fn uniform(value: Amount) -> Self {
        Self { database: value, wal: value, shm: value, journal: value }
    }
}

fn redirected(meta: &fs::Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        if meta.file_attributes() & 0x400 != 0 { return true; } // FILE_ATTRIBUTE_REPARSE_POINT
    }
    meta.file_type().is_symlink()
}

// None means no directory entry, distinct from a present zero-byte file.
fn length(path: &Path) -> Option<Amount> {
    Some(match fs::symlink_metadata(path) {
        Ok(m) if redirected(&m) || !m.is_file() => Amount::Error(ErrorKind::InvalidData),
        Ok(m) if m.len() == 0 => Amount::Empty,
        Ok(m) => Amount::Measured(m.len()),
        Err(e) if e.kind() == ErrorKind::NotFound => return None,
        Err(e) => Amount::Error(e.kind()),
    })
}

pub(crate) fn measure(profile: Option<&Path>) -> Usage {
    let Some(path) = profile else { return Usage::uniform(Amount::Unknown) };
    if path.file_name().is_none() {
        return Usage::uniform(Amount::Error(ErrorKind::InvalidInput));
    }
    // Inspect ancestors from root to leaf before inspecting sidecars.
    let mut dir = std::path::PathBuf::new();
    for component in path.parent().into_iter().flat_map(Path::components) {
        dir.push(component.as_os_str());
        #[cfg(windows)]
        if matches!(component, std::path::Component::Prefix(_)) { continue; }
        match fs::symlink_metadata(&dir) {
            Ok(m) if !redirected(&m) && m.is_dir() => (),
            Ok(_) => return Usage::uniform(Amount::Error(ErrorKind::InvalidData)),
            Err(e) if e.kind() == ErrorKind::NotFound => return Usage::uniform(Amount::Empty),
            Err(e) => return Usage::uniform(Amount::Error(e.kind())),
        }
    }
    let Some(database) = length(path) else { return Usage::uniform(Amount::Empty) };
    if let Amount::Error(_) = database { return Usage::uniform(database); }
    let sidecar = |suffix: &str| {
        let mut name = path.as_os_str().to_owned();
        name.push(suffix);
        length(Path::new(&name)).unwrap_or(Amount::Empty)
    };
    Usage { database, wal: sidecar("-wal"), shm: sidecar("-shm"), journal: sidecar("-journal") }
}

#[cfg(test)]
#[path = "accounting_tests.rs"]
mod tests;
