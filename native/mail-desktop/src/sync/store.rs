//! Disposable, read-only-to-source desktop mirror. Never adopt an existing account database.
use super::{maildir, message, sqlite::Db, Outcome};
use std::{
    ffi::OsString,
    fs, io,
    path::{Path, PathBuf},
};
mod changes;
mod read;
mod schema;
use read::parsed;
#[cfg(test)]
mod tests;

const APPLICATION_ID: i64 = 0x534d444d;
#[cfg(unix)]
fn path_bytes(path: &Path) -> Vec<u8> {
    use std::os::unix::ffi::OsStrExt;
    path.as_os_str().as_bytes().into()
}
#[cfg(unix)]
fn decode_path(bytes: Vec<u8>) -> Result<PathBuf, String> {
    use std::os::unix::ffi::OsStringExt;
    Ok(PathBuf::from(OsString::from_vec(bytes)))
}
#[cfg(windows)]
fn path_bytes(path: &Path) -> Vec<u8> {
    use std::os::windows::ffi::OsStrExt;
    path.as_os_str()
        .encode_wide()
        .flat_map(u16::to_le_bytes)
        .collect()
}
#[cfg(windows)]
fn decode_path(bytes: Vec<u8>) -> Result<PathBuf, String> {
    use std::os::windows::ffi::OsStringExt;
    if bytes.len() % 2 != 0 {
        return Err("Invalid registered Maildir path.".into());
    }
    let wide: Vec<_> = bytes
        .chunks_exact(2)
        .map(|v| u16::from_le_bytes([v[0], v[1]]))
        .collect();
    Ok(PathBuf::from(OsString::from_wide(&wide)))
}
struct Registration {
    source: PathBuf,
    version: i64,
}

fn binding(db: &Db) -> Result<Option<Registration>, String> {
    let id = db.prepare(c"PRAGMA application_id")?;
    if !id.row()? || id.integer(0) != APPLICATION_ID {
        return Ok(None);
    }
    let version = db.prepare(c"PRAGMA user_version")?;
    if !version.row()? || !matches!(version.integer(0), 1 | 2) {
        return Err("Unsupported Maildir profile version.".into());
    }
    let query = db.prepare(c"SELECT source, typeof(source)='blob' FROM mirror")?;
    if !query.row()? || query.integer(1) != 1 {
        return Err("Maildir registration missing.".into());
    }
    let path = decode_path(query.bytes(0)?)?;
    if !path.is_absolute() || query.row()? {
        return Err("Invalid Maildir registration.".into());
    }
    Ok(Some(Registration {
        source: path,
        version: version.integer(0),
    }))
}

// Only upgrading a positively identified v1 mirror opens the profile for writing.
// Existing cached content is usable even while the registered Maildir is offline.
fn prepared(profile: &Path, expected: Option<&Path>) -> Result<Option<PathBuf>, String> {
    match fs::symlink_metadata(profile) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
        Ok(meta) if meta.is_file() => {}
        _ => return Err("Could not open the mail profile as a regular file.".into()),
    }
    let Some(reg) = binding(&Db::open_readonly(profile)?)? else {
        return Ok(None);
    };
    if expected.is_some_and(|source| source != reg.source) {
        return Err("A different source owns this mail profile.".into());
    }
    if reg.version == 1 {
        let db = Db::open(profile)?;
        db.exec(c"BEGIN IMMEDIATE")?;
        match binding(&db)? {
            Some(current) if current.source == reg.source => {
                // Another worker may have just finished this upgrade.
                if current.version == 1 {
                    schema::upgrade_v1(&db)?;
                }
            }
            _ => return Err("Maildir registration changed.".into()),
        }
        db.exec(c"COMMIT")?;
    }
    Ok(Some(reg.source))
}

pub(super) fn source(profile: &Path) -> Result<Option<PathBuf>, String> {
    prepared(profile, None)
}

fn already_registered(profile: &Path, src: &Path) -> Result<(), String> {
    if prepared(profile, Some(src))?.is_some() {
        Ok(())
    } else {
        Err("A different application owns this profile.".into())
    }
}

pub(super) fn register(profile: &Path, src: &Path) -> Result<(), String> {
    if !src.is_absolute() {
        return Err("Choose an absolute Maildir path.".into());
    }
    let published = Db::publish_new(profile, |db| {
        db.exec(c"BEGIN IMMEDIATE")?;
        schema::initialize(db)?;
        let q = db.prepare(c"INSERT INTO mirror(source) VALUES(?)")?;
        q.bind_blob(1, &path_bytes(src))?;
        q.row()?;
        db.exec(c"COMMIT")
    })?;
    if published {
        Ok(())
    } else {
        already_registered(profile, src)
    }
}
fn writer(profile: &Path, src: &Path) -> Result<Db, String> {
    if prepared(profile, Some(src))?.as_deref() != Some(src) {
        return Err("Maildir source does not match this profile.".into());
    }
    let db = Db::open(profile)?;
    db.exec(c"BEGIN IMMEDIATE")?;
    if !binding(&db)?.is_some_and(|r| r.version == 2 && r.source == src) {
        return Err("Maildir registration changed.".into());
    }
    Ok(db)
}
pub(super) fn apply_current(profile: &Path, src: &Path) -> Result<Outcome, String> {
    // Serialize the scan as well as publication. Concurrent readers see the prior committed snapshot.
    let db = writer(profile, src)?;
    let entries =
        maildir::scan(src).map_err(|_| "Could not read the complete Maildir snapshot.")?;
    let result = changes::synchronize(&db, &entries)?;
    db.exec(c"COMMIT")?;
    Ok(result)
}
#[cfg(test)]
fn apply(profile: &Path, src: &Path, entries: &[maildir::Entry]) -> Result<Outcome, String> {
    let db = writer(profile, src)?;
    let result = changes::synchronize(&db, entries)?;
    db.exec(c"COMMIT")?;
    Ok(result)
}
