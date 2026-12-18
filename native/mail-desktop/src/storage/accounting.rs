//! Apparent lengths of the selected SQLite family and its external part files.
//! No database opens, message reads, mirror-source walks or global disk scans.
use crate::draft::{file_id_for_storage, StorageFileId};
use std::{collections::HashSet, fs, io::{self, ErrorKind}, path::{Path, PathBuf}};

#[path = "accounting_parts.rs"]
mod parts;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Amount {
    Unknown,
    Empty,
    Measured(u64),
    Error(ErrorKind),
}

impl Amount {
    fn bytes(n: u64) -> Self {
        if n == 0 { Self::Empty } else { Self::Measured(n) }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct Usage {
    pub database: Amount,
    pub wal: Amount,
    pub shm: Amount,
    pub journal: Amount,
    pub external: Amount,
}

impl Usage {
    fn uniform(value: Amount) -> Self {
        Self { database: value, wal: value, shm: value, journal: value, external: value }
    }

    fn sqlite_error(&self) -> bool {
        [self.database, self.wal, self.shm, self.journal].iter().any(|a| matches!(a, Amount::Error(_)))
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

fn sibling(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(suffix);
    name.into()
}

type Seen = HashSet<StorageFileId>;

// None means no directory entry, distinct from a present zero-byte file.
// NotFound *after* a successful stat is a changed file, not empty storage.
fn file(path: &Path, seen: &mut Seen) -> io::Result<Option<(StorageFileId, Amount)>> {
    let meta = match fs::symlink_metadata(path) {
        Ok(meta) => meta,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(e),
    };
    if redirected(&meta) || !meta.is_file() { return Err(ErrorKind::InvalidData.into()); }
    let id = file_id_for_storage(path, &meta)?;
    let amount = if seen.insert(id) { Amount::bytes(meta.len()) } else { Amount::Empty };
    Ok(Some((id, amount)))
}

struct Family {
    usage: Usage,
    main: Option<StorageFileId>,
}

fn sqlite(path: Option<&Path>, seen: &mut Seen, cancelled: &impl Fn() -> bool) -> Option<Family> {
    if cancelled() { return None; }
    let missing = |v| Some(Family { usage: Usage::uniform(v), main: None });
    let Some(path) = path else { return missing(Amount::Unknown) };
    if path.file_name().is_none() { return missing(Amount::Error(ErrorKind::InvalidInput)); }
    let mut dir = PathBuf::new();
    for component in path.parent().into_iter().flat_map(Path::components) {
        if cancelled() { return None; }
        dir.push(component.as_os_str());
        #[cfg(windows)]
        if matches!(component, std::path::Component::Prefix(_)) { continue; }
        match fs::symlink_metadata(&dir) {
            Ok(m) if !redirected(&m) && m.is_dir() => (),
            Ok(_) => return missing(Amount::Error(ErrorKind::InvalidData)),
            Err(e) if e.kind() == ErrorKind::NotFound => return missing(Amount::Empty),
            Err(e) => return missing(Amount::Error(e.kind())),
        }
    }
    let (main, database) = match file(path, seen) {
        Ok(Some(file)) => file,
        Ok(None) => return missing(Amount::Empty),
        Err(e) => return missing(Amount::Error(e.kind())),
    };
    let mut sidecar = |suffix| match file(&sibling(path, suffix), seen) {
        Ok(Some((_, amount))) => amount,
        Ok(None) => Amount::Empty,
        Err(e) => Amount::Error(e.kind()),
    };
    Some(Family { main: Some(main), usage: Usage {
        database, wal: sidecar("-wal"), shm: sidecar("-shm"), journal: sidecar("-journal"),
        external: Amount::Empty,
    } })
}

/// Assign shared identities once, preferring selected SQLite, then registered
/// draft SQLite, then external parts. Drafts have no external-part layout.
pub(crate) fn measure_scoped_while(profile: Option<&Path>, drafts: Option<&Path>,
        cancelled: &impl Fn() -> bool) -> Option<(Usage, Option<Usage>)> {
    let mut seen = Seen::new();
    let mut selected = sqlite(profile, &mut seen, cancelled)?;
    if profile.is_some() && profile == drafts { return (!cancelled()).then_some((selected.usage, None)); }
    let shared = match drafts {
        Some(path) => Some(sqlite(Some(path), &mut seen, cancelled)?),
        None => None,
    };
    if selected.main.is_some() && shared.as_ref().is_some_and(|d| d.main == selected.main) {
        return (!cancelled()).then_some((selected.usage, None));
    }
    if let (Some(path), Some(_)) = (profile, selected.main) {
        selected.usage.external = parts::measure::<{ parts::BATCH }>(&sibling(path, "_att"), &mut seen, cancelled)?;
        if matches!(selected.usage.external, Amount::Measured(_)) &&
            shared.as_ref().is_some_and(|d| d.usage.sqlite_error()) {
            // Unidentified draft files cannot safely be attributed to this profile.
            selected.usage.external = Amount::Unknown;
        }
    }
    (!cancelled()).then(|| (selected.usage, shared.map(|d| Usage { external: Amount::Empty, ..d.usage })))
}

#[cfg(test)]
fn measure_scoped(profile: Option<&Path>, drafts: Option<&Path>) -> (Usage, Option<Usage>) {
    measure_scoped_while(profile, drafts, &|| false).unwrap()
}

#[cfg(test)]
fn measure(profile: Option<&Path>) -> Usage { measure_scoped(profile, None).0 }

#[cfg(test)]
#[path = "accounting_tests.rs"]
mod tests;
