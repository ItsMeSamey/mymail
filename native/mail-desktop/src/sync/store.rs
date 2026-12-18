//! Disposable, read-only-to-source desktop mirror. Never adopt an existing account database.
use super::{maildir, message, sqlite::Db, Outcome, Refresh};
use std::{
    ffi::OsString,
    fs, io,
    path::{Path, PathBuf},
    sync::Arc,
};
mod changes;
mod cids;
mod read;
mod repair;
mod schema;
#[cfg(test)]
mod tests;

pub(super) const APPLICATION_ID: i64 = 0x534d444d;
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
    registration_snapshot(db, false)
}

fn registration_snapshot(db: &Db, selected_reader: bool) -> Result<Option<Registration>, String> {
    let id = db.prepare(c"PRAGMA application_id")?;
    if !id.row()? || id.integer(0) != APPLICATION_ID {
        return Ok(None);
    }
    let version = db.prepare(c"PRAGMA user_version")?;
    if !version.row()? || !matches!(version.integer(0), 1..=14) {
        return Err("Unsupported Maildir profile version.".into());
    }
    // On explicit reader capture, validate the schema before referencing mirror.
    // Limit its native path to 64 KiB (also covers Win32 extended-length UTF-16).
    let version_id = version.integer(0);
    if selected_reader && (version_id < 4 || !schema::owns_current_schema(db, version_id)?
        || !super::author_store::matches_table(db)?) { return Ok(None); }
    registration_row(db, version_id, selected_reader)
}

pub(super) fn foreground_registration(db: &Db, for_picker: bool) -> Result<Option<PathBuf>, String> {
    let version = schema::version(db)?;
    // V1 needs the ordinary startup migration to expose its cached bodies.
    if for_picker && version == 1 { return Ok(None); }
    if !schema::owns_foreground_schema(db, version)? || (version >= 3 && !super::author_store::matches_table(db)?) {
        return Ok(None);
    }
    Ok(registration_row(db, version, true)?.map(|r| r.source)
        .filter(|p| !p.as_os_str().as_encoded_bytes().contains(&0)))
}

pub(super) fn owns_folder_inbox(db: &Db) -> Result<bool, String> {
    let version = db.prepare(c"PRAGMA user_version")?;
    if !version.row()? || !schema::owns_folder_registration(db, version.integer(0))? { return Ok(false); }
    Ok(registration_row(db, version.integer(0), true)?.is_some_and(|r| !r.source.as_os_str().as_encoded_bytes().contains(&0)))
}

fn registration_row(db: &Db, version_id: i64, bounded: bool) -> Result<Option<Registration>, String> {
    let query = if bounded {
        db.prepare(c"SELECT CASE WHEN typeof(source)='blob' THEN
            CASE WHEN length(source)<=65536 THEN source END END, typeof(source)='blob' FROM mirror")?
    } else {
        db.prepare(c"SELECT source, typeof(source)='blob' FROM mirror")?
    };
    if !query.row()? || query.integer(1) != 1 {
        return Err("Maildir registration missing.".into());
    }
    let path = decode_path(query.bytes(0)?)?;
    if !path.is_absolute() || query.row()? {
        return Err("Invalid Maildir registration.".into());
    }
    Ok(Some(Registration { source: path, version: version_id }))
}

fn registration(profile: &Path) -> Result<Option<Registration>, String> {
    match fs::symlink_metadata(profile) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Ok(meta) if meta.is_file() => binding(&Db::open_readonly(profile)?),
        _ => Err("Could not open the mail profile as a regular file.".into()),
    }
}

// V1 alone cannot expose its cached bodies to the reader. Upgrade only its
// projection on open. Discovery of legacy repair work belongs to an explicit sync.
pub(super) fn prepare_reader(profile: &Path) -> Result<(), String> {
    let Some(reg) = registration(profile)? else { return Ok(()); };
    if reg.version == 1 {
        let db = Db::open(profile)?;
        db.exec(c"BEGIN IMMEDIATE")?;
        let current = bound_to(&db, &reg.source)?;
        if current.version == 1 {
            schema::upgrade_v1(&db)?;
        }
        db.exec(c"COMMIT")?;
    }
    Ok(())
}

fn bound_to(db: &Db, src: &Path) -> Result<Registration, String> {
    binding(db)?.filter(|r| r.source == src)
        .ok_or_else(|| "Maildir registration changed.".into())
}

/// Confirm this is the Maildir authority, rather than guessing from available columns.
pub(super) fn verified_author_version(db: &Db) -> Result<Option<i64>, String> {
    let Some(registration) = binding(db)? else { return Ok(None); };
    Ok(schema::owns_current_schema(db, registration.version)?.then_some(registration.version))
}

/// A reply row may only be used for a positively identified current Maildir,
/// not a foreign account which happens to have a similarly named table.
pub(super) fn reply_schema(db: &Db) -> Result<Option<super::MirrorReply>, String> {
    let Some(registration) = binding(db)? else { return Ok(None); };
    if !matches!(registration.version, 5..=14) || !schema::owns_current_schema(db, registration.version)?
        || !crate::sync::author_store::matches_table(db)? { return Ok(None); }
    Ok(Some(super::MirrorReply::IngestedMaildir { version: registration.version }))
}

/// The caller pins the selected body on its live, exclusively borrowed connection.
pub(crate) unsafe fn owns_maildir_recipient_cache(raw: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { Db::with_borrowed(raw, owns_recipient_schema) }
}

pub(crate) unsafe fn owns_maildir_forward_cache(raw: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { Db::with_borrowed(raw, |db| Ok(registration_snapshot(db, true)?.is_some_and(|r|
        matches!(r.version, 13 | 14) && !r.source.as_os_str().as_encoded_bytes().contains(&0)))) }
}

/// Read-only discovery of the independent Inbox projection.
///
/// # Safety
/// The caller exclusively borrows and pins the live folder read snapshot.
pub(crate) unsafe fn owns_maildir_inbox_preview(raw: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { Db::with_borrowed(raw, |db| {
        if !schema::has_inbox_previews(db)? { return Ok(false); }
        Ok(registration_snapshot(db, true)?.is_some_and(|r|
            r.version >= 6 && !r.source.as_os_str().as_encoded_bytes().contains(&0)))
    }) }
}

fn owns_recipient_schema(db: &Db) -> Result<bool, String> {
    Ok(registration_snapshot(db, true)?.is_some_and(|r| matches!(r.version, 12..=14)
        && !r.source.as_os_str().as_encoded_bytes().contains(&0)))
}

pub(super) fn owns_cid_schema(db: &Db) -> Result<bool, String> {
    let Some(registration) = binding(db)? else { return Ok(false); };
    if !matches!(registration.version, 6..=14) || !schema::owns_current_schema(db, registration.version)? {
        return Ok(false);
    }
    crate::sync::author_store::matches_table(db)
}

pub(super) fn source(profile: &Path) -> Result<Option<PathBuf>, String> {
    Ok(registration(profile)?.map(|r| r.source))
}

fn already_registered(profile: &Path, src: &Path) -> Result<(), String> {
    if source(profile)?.as_deref() == Some(src) {
        Ok(())
    } else {
        Err("A different application owns this profile.".into())
    }
}

pub(super) fn register(profile: &Path, src: &Path) -> Result<(), String> {
    if !src.is_absolute() {
        return Err("Choose an absolute Maildir path.".into());
    }
    let published = Db::publish_new(profile, |db| initialize_registration(db, src))?;
    if published {
        Ok(())
    } else {
        already_registered(profile, src)
    }
}
fn initialize_registration(db: &Db, src: &Path) -> Result<(), String> {
    db.exec(c"BEGIN IMMEDIATE")?;
    schema::initialize(db)?;
    let q = db.prepare(c"INSERT INTO mirror(source) VALUES(?)")?;
    q.bind_blob(1, &path_bytes(src))?;
    q.row()?;
    db.exec(c"COMMIT")
}

/// The file and canonical Maildir belong to the chooser action. A later local
/// dispatch must not rediscover a possibly different source at the profile path.
pub(crate) struct RegisteredMaildir { pub(crate) target: FirstMaildirScan, pub(crate) fresh: bool }

fn create_selected(profile: &Path, source: &Path) -> Result<Option<Arc<fs::File>>, String> {
    Db::publish_new_with(profile, Arc::new, |db, stage, file| {
        if !db.matches_selected_file(file, stage) { return Err("Could not verify the new Maildir profile.".into()); }
        initialize_registration(db, source)
    })
}

#[cfg(test)]
pub(super) fn register_selected(profile: &Path, source: PathBuf) -> Result<RegisteredMaildir, String> {
    let held = match fs::symlink_metadata(profile) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => None,
        Ok(meta) if meta.is_file() => Some(Arc::new(crate::store::open_file_witness(profile)
            .map_err(|_| "Could not open the selected Maildir profile.")?)),
        _ => return Err("Could not open the selected Maildir profile as a regular file.".into()),
    };
    RegisteredMaildir::from_picker(profile, source, held)
}

impl RegisteredMaildir {
    // A welcome action can only create. An existing account can only use its
    // original file. Never create a replacement for a disappeared account.
    pub(super) fn from_picker(profile: &Path, source: PathBuf, held: Option<Arc<fs::File>>) -> Result<Self, String> {
        let fresh = held.is_none();
        let file = match held {
            Some(file) => file,
            None => create_selected(profile, &source)?.ok_or(crate::store::SOURCE_CHANGED)?,
        };
        let selected = Self { target: FirstMaildirScan { file, source }, fresh };
        if !selected.is_current(profile) { return Err("The profile does not match the selected Maildir.".into()); }
        Ok(selected)
    }

    pub(crate) fn watched(profile: &Path) -> Result<Option<Self>, String> {
        let Some(source) = source(profile)? else { return Ok(None); };
        let file = crate::store::open_file_witness(profile).map_err(|_| crate::store::SOURCE_CHANGED)?;
        Self::from_picker(profile, source, Some(Arc::new(file))).map(Some)
    }

    pub(crate) fn sync_watched(&self, profile: &Path) -> Result<Outcome, String> {
        ordinary_scan(profile, &self.target.source, Refresh::Automatic, None, &self.target.file)
    }
    pub(crate) fn is_current(&self, profile: &Path) -> bool {
        let valid = || -> Result<bool, String> {
            let db = Db::open_readonly(profile)?;
            if !db.matches_selected_file(&self.target.file, profile) { return Ok(false); }
            let pin = db.prepare(c"SELECT 1 FROM main.sqlite_master WHERE type='table' AND name='mirror'")?;
            if !pin.row()? { return Ok(false); }
            let current = bound_to(&db, &self.target.source)?;
            Ok(current.source.as_os_str() == self.target.source.as_os_str()
                && (current.version < 3 || (schema::owns_current_schema(&db, current.version)?
                && super::author_store::matches_table(&db)?)) && db.matches_selected_file(&self.target.file, profile))
        };
        valid().unwrap_or(false)
    }

    pub(crate) fn scan(&self, profile: &Path) -> Result<Outcome, String> {
        if self.fresh { return retry_first_maildir_scan(profile, &self.target); }
        ordinary_scan(profile, &self.target.source, Refresh::Manual, None, &self.target.file)
    }
}

#[cfg(test)]
fn writer(profile: &Path, src: &Path, refresh: Refresh) -> Result<Db, String> {
    bound_writer(profile, src, refresh, None, false)
}

fn bound_writer(profile: &Path, src: &Path, refresh: Refresh, file: Option<&fs::File>, pending_only: bool) -> Result<Db, String> {
    if file.is_none() && !registration(profile)?.is_some_and(|r| r.source == src) {
        return Err("Maildir source does not match this profile.".into());
    }
    let db = Db::open(profile)?;
    if file.is_some_and(|f| !db.matches_selected_file(f, profile)) {
        return Err("The selected Maildir profile changed.".into());
    }
    begin_writer(db, profile, src, refresh, file, pending_only, None)
}

fn verified_source(db: &Db, src: &Path, refresh: Refresh) -> Result<Registration, String> {
    let current = bound_to(db, src)?;
    if current.source.as_os_str() != src.as_os_str() {
        return Err("The selected Maildir registration changed.".into());
    }
    if (current.version >= 9 || (matches!(current.version, 6..=8) && refresh == Refresh::Automatic))
        && (!schema::owns_current_schema(db, current.version)?
        || !crate::sync::author_store::matches_table(db)?) {
        return Err("Unrecognized current Maildir schema; the profile was not changed.".into());
    }
    Ok(current)
}

fn revision(db: &Db) -> Result<i64, String> {
    let row = db.prepare(c"PRAGMA data_version")?;
    if !row.row()? { return Err("Cannot verify the Maildir snapshot.".into()); }
    Ok(row.integer(0))
}

fn begin_writer(db: Db, profile: &Path, src: &Path, refresh: Refresh, file: Option<&fs::File>,
    pending_only: bool, before: Option<i64>) -> Result<Db, String> {
    db.exec(c"BEGIN IMMEDIATE")?;
    if let Some(expected) = before {
        if revision(&db)? != expected {
            return Err("The Maildir profile changed during the scan. Refresh again.".into());
        }
    }
    if file.is_some_and(|f| !db.matches_selected_file(f, profile)) {
        return Err("The selected Maildir profile changed.".into());
    }
    if pending_only {
        let registration = registration_snapshot(&db, true)?
            .filter(|r| matches!(r.version, 10..=14) && r.source == src)
            .ok_or("The selected Maildir registration changed.")?;
        if registration.version == 11 { schema::upgrade_v11(&db)?; }
        if matches!(registration.version, 11 | 12) { schema::upgrade_v12(&db)?; }
        if matches!(registration.version, 11..=13) { schema::upgrade_v13(&db)?; }
        return Ok(db);
    }
    let current = verified_source(&db, src, refresh)?;
    if current.version == 1 {
        schema::upgrade_v1(&db)?;
    }
    if current.version <= 2 {
        schema::upgrade_v2(&db)?;
    }
    if current.version <= 3 {
        schema::upgrade_v3(&db)?;
    }
    if current.version <= 4 {
        schema::upgrade_v4(&db)?;
    }
    if current.version <= 5 {
        schema::upgrade_v5(&db)?;
    }
    if current.version <= 6 && refresh == Refresh::Manual {
        schema::upgrade_v6(&db)?;
    }
    if current.version <= 7 && refresh == Refresh::Manual {
        schema::upgrade_v7(&db)?;
    }
    if current.version <= 8 && refresh == Refresh::Manual {
        schema::upgrade_v8(&db)?;
    }
    if current.version == 11 && refresh == Refresh::Manual {
        schema::upgrade_v11(&db)?;
    }
    if matches!(current.version, 11 | 12) && refresh == Refresh::Manual { schema::upgrade_v12(&db)?; }
    if matches!(current.version, 11..=13) && refresh == Refresh::Manual { schema::upgrade_v13(&db)?; }
    // The first successful sync commits migration, cursor and projections
    // together. Dropping this handle rolls back an offline/failed first pass.
    Ok(db)
}
// A first-scan offer names the published registration, never a path-only refresh.
pub(crate) struct FirstMaildirScan {
    pub(crate) file: Arc<fs::File>,
    pub(crate) source: PathBuf,
}

/// Read only inside the reader's existing folder transaction, after validation of the exact pending-scan schema.
pub(crate) unsafe fn first_scan_source(handle: *mut std::ffi::c_void) -> Result<Option<PathBuf>, String> {
    unsafe { Db::with_borrowed(handle, |db| {
        let q = db.prepare(c"SELECT CASE WHEN typeof(source)='blob' AND length(source)<=65536 THEN source END
            FROM main.mirror WHERE typeof(first_scan_pending)='integer' AND first_scan_pending=1")?;
        if !q.row()? { return Ok(None); }
        let source = decode_path(q.bytes(0)?)?;
        if !source.is_absolute() { return Err("Invalid Maildir registration.".into()); }
        Ok(Some(source))
    }) }
}

pub(crate) fn retry_first_maildir_scan(profile: &Path, target: &FirstMaildirScan) -> Result<Outcome, String> {
    let db = bound_writer(profile, &target.source, Refresh::Manual, Some(&target.file), true)?;
    let pending = db.prepare(c"SELECT first_scan_pending FROM main.mirror WHERE typeof(first_scan_pending)='integer'")?;
    if !pending.row()? { return Err("Maildir registration missing.".into()); }
    match pending.integer(0) {
        // Another pass committed even an empty source. Never scan it a second time.
        0 if db.matches_selected_file(&target.file, profile) =>
            return Ok(Outcome::Synced { added: 0, updated: 0, removed: 0 }),
        1 => (),
        _ => return Err("Invalid Maildir registration.".into()),
    }
    drop(pending);
    // Only a pending first scan stays serialized with its claim.
    let entries = maildir::scan(&target.source).map_err(|_| "Could not read the complete Maildir snapshot.")?;
    apply_scan(&db, profile, &target.source, Refresh::Manual, None, &target.file, &entries)
}

// This token originates only from the reader's pinned row. Keep the original
// profile file alive across dispatch; a path or copied SQLite ID is not enough.
pub(crate) struct ManualMaildirTarget {
    profile_file: Arc<fs::File>,
    source: PathBuf,
    id: i64,
    stamp: repair::Stamp,
}

/// # Safety
/// The caller pins and exclusively borrows its live selected reader transaction.
pub(crate) unsafe fn capture_manual_maildir_target(handle: *mut std::ffi::c_void,
    held: &Arc<fs::File>, profile: &Path, folder: i64, id: i64) -> Result<Option<ManualMaildirTarget>, String> {
    if folder != 1 || id <= 0 { return Ok(None); }
    unsafe { Db::with_borrowed(handle, |db| {
        if !db.matches_selected_file(held, profile) { return Ok(None); }
        let Some(reg) = registration_snapshot(db, true)? else { return Ok(None); };
        let Some(stamp) = repair::missing_stamp(db, id)? else { return Ok(None); };
        Ok(Some(ManualMaildirTarget { profile_file: Arc::clone(held), source: reg.source, id, stamp }))
    }) }
}

#[cfg(test)]
pub(super) fn apply_current(profile: &Path, src: &Path, refresh: Refresh) -> Result<Outcome, String> {
    apply_selected(profile, src, refresh, None)
}

pub(super) fn apply_held(profile: &Path, source: &Path, selected: Option<&ManualMaildirTarget>,
    file: &fs::File) -> Result<Outcome, String> {
    ordinary_scan(profile, source, Refresh::Manual, selected, file)
}

pub(super) fn apply_selected(profile: &Path, src: &Path, refresh: Refresh,
    target: Option<&ManualMaildirTarget>) -> Result<Outcome, String> {
    if !registration(profile)?.is_some_and(|r| r.source.as_os_str() == src.as_os_str()) {
        return Err("Maildir source does not match this profile.".into());
    }
    let file = fs::File::open(profile).map_err(|_| "Cannot hold the registered Maildir profile.")?;
    ordinary_scan(profile, src, refresh, target, &file)
}

// Compare data_version on the SAME connection on opposite sides of the
// filesystem pass. Another committer invalidates stale observations even if
// all file sizes, keys, flags and directory timestamps later match again.
fn ordinary_scan(profile: &Path, src: &Path, refresh: Refresh, target: Option<&ManualMaildirTarget>,
    file: &fs::File) -> Result<Outcome, String> {
    let db = Db::open(profile)?;
    if !db.matches_selected_file(file, profile) {
        return Err("The selected Maildir profile changed.".into());
    }
    db.exec(c"BEGIN")?;
    verified_source(&db, src, refresh)?;
    let before = revision(&db)?;
    db.exec(c"COMMIT")?;
    let inventory = maildir::snapshot(src).map_err(|_| "Could not read the complete Maildir snapshot.")?;
    let db = begin_writer(db, profile, src, refresh, Some(file), false, Some(before))?;
    inventory.verify().map_err(|_| "The Maildir changed during the scan. Refresh again.")?;
    apply_scan(&db, profile, src, refresh, target, file, &inventory.entries)
}

fn apply_scan(db: &Db, profile: &Path, src: &Path, refresh: Refresh, target: Option<&ManualMaildirTarget>,
    file: &fs::File, entries: &[maildir::Entry]) -> Result<Outcome, String> {
    let selected = target.filter(|t| refresh == Refresh::Manual && t.source == src)
        .and_then(|t| repair::selected_entry(db, profile, t, entries)
            .map(|entry| (profile, t, entry)));
    let outcome = synchronize(db, entries, refresh, selected)?;
    if !db.matches_selected_file(file, profile) {
        return Err("The selected Maildir profile changed.".into());
    }
    db.exec(c"COMMIT")?;
    Ok(outcome)
}
#[cfg(test)]
fn apply(profile: &Path, src: &Path, entries: &[maildir::Entry]) -> Result<Outcome, String> {
    let db = writer(profile, src, Refresh::Manual)?;
    let outcome = synchronize(&db, entries, Refresh::Manual, None)?;
    db.exec(c"COMMIT")?;
    Ok(outcome)
}

// After the existing single filesystem scan, collect bounded old metadata, merge
// ordinary changes, then repair just unmatched projections in the same transaction.
fn synchronize(db: &Db, entries: &[maildir::Entry], refresh: Refresh,
    selected: Option<(&Path, &ManualMaildirTarget, &maildir::Entry)>) -> Result<Outcome, String> {
    let version = schema::version(db)?;
    let plan = repair::plan(db, entries, refresh)?;
    let Outcome::Synced { added, updated, removed } = changes::synchronize(db, entries, version)? else {
        return Err("Incomplete Maildir change reconciliation.".into());
    };
    let progress = repair::pass(db, entries, plan, version >= 11)?;
    let recovered = match selected {
        Some((profile, target, entry)) => repair::selected_body(db, profile, target, entry, version >= 11)?,
        None => false,
    };
    let updated = updated + progress.updated + usize::from(recovered);
    if matches!(version, 10..=14) {
        db.exec(c"UPDATE main.mirror SET first_scan_pending=0 WHERE first_scan_pending=1")?;
    }
    Ok(if progress.more {
        Outcome::MoreAvailable { added, updated, removed }
    } else {
        Outcome::Synced { added, updated, removed }
    })
}
