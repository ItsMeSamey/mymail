//! Read-only IMAP mirror. An old UIDVALIDITY stays visible while its
//! replacement downloads; the final page publishes the new epoch atomically.
mod dates;
mod inbox_excerpt;
mod reconcile;
mod repair;
pub(in crate::sync) use repair::repair_bound;
pub(in crate::sync) use reconcile::reconcile_bound;

use super::{
    imap::{self, Checkpoint},
    message,
    sqlite::Db,
};
use std::{
    fs,
    io::{self, BufReader, Read, Write},
    path::Path,
};
use super::vault;
use crate::store::companions_absent;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Mailbox {
    pub host: String,
    pub port: u16,
    /// Non-secret account identifier, not an authentication token.
    pub account: String,
    /// Mailbox in the IMAP session's negotiated wire encoding.
    pub mailbox: String,
}

impl Mailbox {
    fn validate(&self) -> Result<(), String> {
        let domain = !self.host.is_empty()
            && self.host.len() <= 253
            && self
                .host
                .strip_suffix('.')
                .unwrap_or(&self.host)
                .split('.')
                .all(|part| {
                    !part.is_empty()
                        && part.len() <= 63
                        && !part.starts_with('-')
                        && !part.ends_with('-')
                        && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
                });
        if self.port == 0
            || !(domain || self.host.parse::<std::net::IpAddr>().is_ok())
            || self.account.trim().is_empty()
            || self.account.len() > 320
            || self.account.chars().any(char::is_control)
            || self.mailbox.is_empty()
            || self.mailbox.len() > 4096
            || !self.mailbox.bytes().all(|b| (32..127).contains(&b))
        {
            return Err("Invalid IMAP mailbox configuration.".into());
        }
        Ok(())
    }
}

#[derive(Debug)]
pub struct PageReport {
    /// Changes published to the active epoch, not an unpublished replacement.
    pub added: usize,
    pub removed: usize,
    pub caught_up: bool,
}

pub(crate) const APPLICATION_ID: i64 = 0x4d49_4d50;
const _: () = assert!(
    super::maildir::TRASHED == 8 && super::maildir::SEEN == 4 && super::maildir::FLAGGED == 32
);
const SCHEMA: &std::ffi::CStr = c"BEGIN IMMEDIATE;
    PRAGMA application_id=0x4D494D50; PRAGMA user_version=1;
    CREATE TABLE remote(id INTEGER PRIMARY KEY CHECK(id=1), host TEXT NOT NULL, port INTEGER NOT NULL,
        account TEXT NOT NULL, mailbox TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 0,
        epoch INTEGER NOT NULL DEFAULT 0, through_uid INTEGER NOT NULL DEFAULT 0, instance INTEGER NOT NULL DEFAULT (random()));
    CREATE TABLE imap_messages(id INTEGER PRIMARY KEY AUTOINCREMENT, epoch INTEGER NOT NULL, uid INTEGER NOT NULL,
        flags INTEGER NOT NULL, subject TEXT NOT NULL, sender TEXT, raw BLOB NOT NULL, complete INTEGER NOT NULL,
        html INTEGER NOT NULL, text_start INTEGER, decoded BLOB, UNIQUE(epoch,uid));
    CREATE INDEX imap_epoch_list ON imap_messages(epoch,id DESC);
    CREATE VIEW folders AS SELECT id, mailbox AS name, mailbox AS server_id, 1 AS visible,
        CASE WHEN mailbox='INBOX' COLLATE NOCASE THEN 'inbox' ELSE 'regular' END AS type FROM remote;
    CREATE VIEW messages AS SELECT m.id,r.id AS folder_id,m.subject,(m.flags & 8) != 0 AS deleted,
        0 AS empty,NULL AS date,m.id AS message_part_id,NULL AS encryption_type,
        (m.flags & 4) != 0 AS read,(m.flags & 32) != 0 AS flagged,m.sender AS sender_list
        FROM remote r JOIN imap_messages m ON m.epoch=r.active;
    CREATE VIEW message_parts AS SELECT id,id AS root,-1 AS parent,
        CASE html WHEN 1 THEN 'text/html' ELSE 'text/plain' END AS mime_type,
        NULL AS content_id,NULL AS header,NULL AS display_name,'8bit' AS encoding,'utf-8' AS charset,1 AS data_location,
        CASE WHEN text_start IS NULL THEN decoded ELSE substr(raw,text_start) END AS data,
        0 AS seq FROM imap_messages WHERE text_start IS NOT NULL OR decoded IS NOT NULL;";

fn projection_ddl(batch: &'static std::ffi::CStr, start: &[u8]) -> &'static [u8] {
    batch.to_bytes().split(|&b| b == b';').map(<[u8]>::trim_ascii)
        .find(|sql| sql.starts_with(start)).expect("static mirror view DDL")
}

// SQLite inserts the new column before the published UNIQUE table constraint.
// No default or CHECK: old payloads stay untouched and their marker stays NULL.
const PAYLOAD_V5: &std::ffi::CStr = c"CREATE TABLE imap_messages(id INTEGER PRIMARY KEY AUTOINCREMENT, epoch INTEGER NOT NULL, uid INTEGER NOT NULL,
        flags INTEGER NOT NULL, subject TEXT NOT NULL, sender TEXT, raw BLOB NOT NULL, complete INTEGER NOT NULL,
        html INTEGER NOT NULL, text_start INTEGER, decoded BLOB, has_attachments INTEGER, UNIQUE(epoch,uid))";

fn payload_matches(db: &Db, version: i64) -> Result<bool, String> {
    let ddl = if version == 5 { PAYLOAD_V5.to_bytes() } else { projection_ddl(SCHEMA, b"CREATE TABLE imap_messages(") };
    let q = db.prepare(c"SELECT sql FROM main.sqlite_master WHERE type='table' AND name='imap_messages'")?;
    Ok(q.row()? && q.key_order(0, ddl)?.is_eq())
}

pub(crate) fn folder_view_ddl() -> &'static [u8] {
    projection_ddl(SCHEMA, b"CREATE VIEW folders AS ")
}

fn scalar(db: &Db, sql: &std::ffi::CStr) -> Result<i64, String> {
    let q = db.prepare(sql)?;
    if !q.row()? {
        return Err("Missing IMAP mirror metadata.".into());
    }
    Ok(q.integer(0))
}

fn owned(db: &Db) -> Result<bool, String> {
    if scalar(db, c"PRAGMA application_id")? != APPLICATION_ID {
        return Ok(false);
    }
    if !matches!(scalar(db, c"PRAGMA user_version")?, 1..=5) {
        return Err("Unsupported desktop IMAP mirror version.".into());
    }
    Ok(true)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Cursor {
    instance: i64,
    active: u32,
    epoch: u32,
    through: u32,
}

fn read(db: &Db) -> Result<(Mailbox, Cursor), String> {
    let q = db.prepare(
        c"SELECT host,port,account,mailbox,active,epoch,through_uid,instance FROM remote WHERE id=1",
    )?;
    if !q.row()? {
        return Err("Missing IMAP mailbox registration.".into());
    }
    let text = |col| {
        String::from_utf8(q.bytes(col)?).map_err(|_| "Invalid registered mailbox text.".to_owned())
    };
    let num =
        |col| u32::try_from(q.integer(col)).map_err(|_| "Invalid mailbox checkpoint.".to_owned());
    let mailbox = Mailbox {
        host: text(0)?,
        port: u16::try_from(q.integer(1)).map_err(|_| "Invalid registered IMAP port.")?,
        account: text(2)?,
        mailbox: text(3)?,
    };
    mailbox.validate()?;
    let cursor = Cursor {
        instance: q.integer(7),
        active: num(4)?,
        epoch: num(5)?,
        through: num(6)?,
    };
    if (cursor.epoch == 0) != (cursor.active == 0) || (cursor.epoch == 0 && cursor.through != 0) {
        return Err("Invalid mailbox checkpoint.".into());
    }
    Ok((mailbox, cursor))
}

// Bound the original decoder's input and require exactly one configured mailbox.
fn bounded_registration(db: &Db, version: i64, inbox_only: bool) -> Result<Option<(Mailbox, Cursor)>, String> {
    if !matches!(version, 1..=5)
        || !repair::canonical(db, SCHEMA, "remote", b"CREATE TABLE remote(")? { return Ok(None); }
    let q = db.prepare(c"SELECT id=1 AND typeof(mailbox)='text' AND length(CAST(mailbox AS BLOB)) BETWEEN 1 AND 8192
        AND (NOT ? OR mailbox='INBOX' COLLATE NOCASE)
        AND typeof(host)='text' AND length(CAST(host AS BLOB)) BETWEEN 1 AND 506
        AND typeof(account)='text' AND length(CAST(account AS BLOB)) BETWEEN 1 AND 640
        AND typeof(port)='integer' AND typeof(epoch)='integer' AND typeof(active)='integer'
        AND typeof(through_uid)='integer' AND typeof(instance)='integer' FROM main.remote LIMIT 2")?;
    q.bind_int(1,i64::from(inbox_only))?;
    if !q.row()? || q.integer(0) != 1 || q.row()? { return Ok(None); }
    read(db).map(Some)
}

pub(super) const CURRENT_VERSION: i64 = 5;

pub(super) fn foreground_registration(db: &Db, for_picker: bool) -> Result<Option<(Mailbox,i64,i64)>, String> {
    let version = scalar(db, c"PRAGMA user_version")?;
    if for_picker && version != CURRENT_VERSION { return Ok(None); }
    let Some((mailbox, cursor)) = bounded_registration(db, version, false)? else { return Ok(None); };
    if version == 1 { reconcile::verify_v1(db)?; } else { repair::verify(db, version)?; }
    Ok(Some((mailbox, cursor.instance, version)))
}

/// A single INBOX in the original folder view, backed by its own valid registration.
pub(super) fn owns_folder_inbox(db: &Db) -> Result<bool, String> {
    Ok(repair::canonical(db, SCHEMA, "folders", b"CREATE VIEW folders AS ")?
        && bounded_registration(db, scalar(db, c"PRAGMA user_version")?, true)?.is_some())
}

/// Check this same open database before interpreting app-owned author rows.
pub(super) fn owns_author_schema(db: &Db) -> Result<bool, String> {
    if scalar(db, c"PRAGMA application_id")? != APPLICATION_ID
        || !matches!(scalar(db, c"PRAGMA user_version")?, 3..=5)
    {
        return Ok(false);
    }
    read(db)?;
    reconcile::owns_author_views(db)
}

// The author projection verifies active-epoch views. Reply additionally reads
// original octets, so require the original physical payload table, not a view
// or a table with expressions imitating that format.
pub(super) fn owns_reply_schema(db: &Db) -> Result<bool, String> {
    if !owns_author_schema(db)? { return Ok(false); }
    payload_matches(db, scalar(db, c"PRAGMA user_version")?)
}

/// The reader holds the selected visible row at SQLITE_ROW throughout disclosure.
/// Verify the physical mailbox registration before using its active epoch to read original headers.
pub(crate) unsafe fn owns_imap_header_source(handle: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { Db::with_borrowed(handle, physical_payload) }
}

/// The selected reader pins this handle while checking the registration, raw
/// table, active feed and its version's body view. No repair window is created.
pub(crate) unsafe fn owns_selected_body_cache(handle: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { Db::with_borrowed(handle, |db| {
        let version = scalar(db, c"PRAGMA user_version")?;
        if !matches!(version, 2..=5) || scalar(db, c"PRAGMA application_id")? != APPLICATION_ID { return Ok(false); }
        repair::verify(db, version)?;
        Ok(true)
    }) }
}

fn physical_payload(db: &Db) -> Result<bool, String> {
    if !repair::canonical(db, SCHEMA, "remote", b"CREATE TABLE remote(")? { return Ok(false); }
    owns_reply_schema(db)
}

/// Inspect the read-only page snapshot. The physical source must match before
/// reading either projection; a damaged body layout needn't hide genuine flags.
/// Preview Some(false) admits the original layout, Some(true) its repair overlay.
pub(crate) unsafe fn imap_page_layout(handle: *mut std::ffi::c_void) -> Result<(Option<bool>, bool, bool), String> {
    unsafe { Db::with_borrowed(handle, |db| {
        if !physical_payload(db)? { return Ok((None, false, false)); }
        let flags = repair::canonical(db, reconcile::v2_catalog().0, "imap_flag_overrides", b"CREATE TABLE imap_flag_overrides(");
        Ok((repair::preview_layout(db).ok().flatten(), flags.unwrap_or(false), scalar(db, c"PRAGMA user_version")? == 5))
    }) }
}

/// Admit only the optional excerpt projection in the caller's pinned Inbox
/// snapshot. An absent or foreign layout never supplies display text.
///
/// # Safety
/// The caller must exclusively borrow a live SQLite handle and hold its read
/// snapshot through the preview query.
pub(crate) unsafe fn owns_imap_inbox_preview(handle: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { Db::with_borrowed(handle, |db| {
        let version = scalar(db, c"PRAGMA user_version")?;
        Ok(version == CURRENT_VERSION
            && scalar(db, c"PRAGMA application_id")? == APPLICATION_ID
            && inbox_excerpt::matches(db)?
            && owns_folder_inbox(db)?
            && payload_matches(db, version)?
            && reconcile::owns_author_views(db)?)
    }) }
}

fn open_registered(profile: &Path) -> Result<Option<Db>, String> {
    match fs::symlink_metadata(profile) {
        Ok(info) if info.is_file() => (),
        Ok(_) => return Err("The IMAP profile must be a regular file.".into()),
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(_) => return Err("Cannot inspect the selected desktop profile.".into()),
    }
    let db = Db::open_readonly(profile)?;
    if !owned(&db)? {
        return Ok(None);
    }
    Ok(Some(db))
}

// One admitted registration per pass. A copied profile has the same random
// instance and command line, so the still-open OS file is part of the witness.
pub(super) struct Registration {
    pub(super) file: std::sync::Arc<fs::File>,
    pub(super) mailbox: Mailbox,
    pub(super) instance: i64,
}

const REPLACED: &str = "The registered IMAP source changed. Reopen the intended profile.";

impl Registration {
    pub(super) fn capture(profile: &Path) -> Result<Option<Self>, String> {
        let Some(db) = open_registered(profile)? else { return Ok(None); };
        let file = std::sync::Arc::new(fs::File::open(profile).map_err(|_| REPLACED)?);
        db.exec(c"BEGIN")?;
        let (mailbox, cursor) = bounded_registration(&db, scalar(&db, c"PRAGMA user_version")?, false)?
            .ok_or(REPLACED)?;
        let target = Self { file, mailbox, instance: cursor.instance };
        target.check_file(&db, profile)?;
        db.exec(c"COMMIT")?;
        Ok(Some(target))
    }

    #[cfg(test)]
    pub(super) fn matching(profile: &Path, mailbox: &Mailbox) -> Result<Self, String> {
        Self::capture(profile)?.filter(|target| &target.mailbox == mailbox).ok_or_else(|| REPLACED.into())
    }

    fn check_file(&self, db: &Db, profile: &Path) -> Result<(), String> {
        if !fs::symlink_metadata(profile).is_ok_and(|meta| meta.is_file())
            || !db.matches_selected_file(&self.file, profile) {
            return Err(REPLACED.into());
        }
        Ok(())
    }

    fn check(&self, db: &Db, profile: &Path) -> Result<(), String> {
        self.check_file(db, profile)?;
        let (mailbox, cursor) = bounded_registration(db, scalar(db, c"PRAGMA user_version")?, false)?
            .ok_or(REPLACED)?;
        if mailbox != self.mailbox || cursor.instance != self.instance { return Err(REPLACED.into()); }
        self.check_file(db, profile)
    }

    pub(super) fn current(&self, profile: &Path) -> Result<(), String> {
        let db = open_registered(profile)?.ok_or(REPLACED)?;
        db.exec(c"BEGIN")?;
        self.check(&db, profile)?;
        db.exec(c"COMMIT")
    }
}

pub fn registered(profile: &Path) -> Result<Option<Mailbox>, String> {
    Ok(Registration::capture(profile)?.map(|registration| registration.mailbox))
}

/// The desktop form accepts only user-facing labels and mailbox names. It
/// never receives authentication data or attempts to discover a server.
pub(crate) struct ImapSetup(Mailbox);
impl ImapSetup {
    pub(crate) fn parse(host: &str, port: &str, label: &str, folder: &str) -> Result<Self, &'static str> {
        if host.len() > 253 || port.len() > 5 || label.len() > 320 {
            return Err("Check the server, port and label lengths.");
        }
        let port = port.trim();
        let port = port.parse::<u16>().ok().filter(|&n| n != 0 && port.bytes().all(|b| b.is_ascii_digit()))
            .ok_or("Enter a port between 1 and 65535.")?;
        let account = label.trim();
        if vault::reserved(account) || account.is_empty() || account.len() > 320
            || account.contains(|ch: char| ch.is_control() || matches!(ch, '\u{2028}' | '\u{2029}')) {
            return Err("Enter a short, single-line account label.");
        }
        let mailbox = Mailbox {
            host: host.trim().to_owned(), port, account: account.to_owned(),
            mailbox: crate::imap_name::logical_name(folder)?,
        };
        mailbox.validate().map_err(|_| "Enter a server name or IP address, without a URL or port.")?;
        Ok(Self(mailbox))
    }

    /// Unlike idempotent command-line registration, even an identical account
    /// at this name is not the result of this Welcome visit.
    pub(crate) fn create(self, profile: &Path) -> Result<(std::sync::Arc<fs::File>, super::RefreshSource), String> {
        self.publish(profile, None)
    }

    pub(crate) fn create_with_password(self, profile: &Path, login: &vault::Credentials)
        -> Result<(std::sync::Arc<fs::File>, super::RefreshSource), String> {
        self.publish(profile, Some(login))
    }

    fn publish(mut self, profile: &Path, login: Option<&vault::Credentials>)
        -> Result<(std::sync::Arc<fs::File>, super::RefreshSource), String> {
        if !companions_absent(profile) { return Err(REPLACED.into()); }
        // A new password-bound mirror never contains the username, a
        // username hash, or even a user-supplied label. Never upgrade in place.
        if login.is_some() { self.0.account = vault::PENDING.into(); }
        prepare_destination(profile, &self.0)?;
        let mut instance = None;
        let mut installed = None;
        let result = Db::publish_new_with(profile, std::sync::Arc::new, |db, stage, file| {
            if !db.matches_selected_file(file, stage) { return Err(REPLACED.into()); }
            initialize(db, &self.0)?;
            let id = scalar(db, c"SELECT instance FROM remote WHERE id=1")?;
            instance = Some(id);
            if let Some(login) = login {
                self.0.account = vault::identifier(id);
                let set = db.prepare(c"UPDATE remote SET account=? WHERE id=1 AND instance=? AND account=?")?;
                set.bind_text(1, &self.0.account)?;
                set.bind_int(2, id)?;
                set.bind_text(3, vault::PENDING)?;
                set.row()?;
                drop(set);
                let staged = Registration { file: file.clone(), mailbox: self.0.clone(), instance: id };
                staged.check(db, stage)?;
                let key = vault::Key::for_profile(file, &staged.mailbox, id)?;
                // No SQLite transaction across a possible OS unlock prompt.
                if !companions_absent(profile) || !fs::symlink_metadata(profile)
                    .is_err_and(|e| e.kind() == io::ErrorKind::NotFound) { return Err(REPLACED.into()); }
                key.install(login)?;
                installed = Some(key);
                if !companions_absent(profile) { return Err(REPLACED.into()); }
                staged.check(db, stage)?;
            }
            if !db.matches_selected_file(file, stage) { return Err(REPLACED.into()); }
            Ok(())
        });
        if !matches!(&result, Ok(Some(_))) {
            // Never remove a pre-existing item or another setup's winning
            // file. Only this attempt can own the unpublished scoped entry.
            if let Some(key) = installed {
                key.discard_new().map_err(|_| "Setup failed. Remove the unused Email sign-in in the system password store.")?;
            }
        }
        let file = result?.ok_or(REPLACED)?;
        let receipt = Registration { file, mailbox: self.0, instance: instance.ok_or(REPLACED)? };
        if !companions_absent(profile) { return Err(REPLACED.into()); }
        receipt.current(profile)?;
        Ok((receipt.file, super::RefreshSource::Imap {
            mailbox: receipt.mailbox, instance: receipt.instance, current_layout: true,
        }))
    }
}

/// Register only a new profile or an identical registration. Do not take
/// ownership of a foreign database, empty file, or different account.
pub fn register(profile: &Path, mailbox: &Mailbox) -> Result<(), String> {
    if vault::reserved(&mailbox.account) { return Err("Reserved account label.".into()); }
    prepare_destination(profile, mailbox)?;
    if Db::publish_new(profile, |db| initialize(db, mailbox))? || registered(profile)?.as_ref() == Some(mailbox) {
        return Ok(());
    }
    Err("This existing desktop profile belongs to another source.".into())
}

fn prepare_destination(profile: &Path, mailbox: &Mailbox) -> Result<(), String> {
    mailbox.validate()?;
    if profile.file_name().is_none() {
        return Err("Choose a file for the IMAP profile.".into());
    }
    if let Some(dir) = profile.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(dir).map_err(|_| "Cannot create the IMAP profile directory.")?;
    }
    Ok(())
}

fn initialize(db: &Db, mailbox: &Mailbox) -> Result<(), String> {
    db.exec(SCHEMA)?;
    let q =
        db.prepare(c"INSERT INTO remote(id,host,port,account,mailbox) VALUES(1,?,?,?,?)")?;
    q.bind_text(1, &mailbox.host)?;
    q.bind_int(2, mailbox.port.into())?;
    q.bind_text(3, &mailbox.account)?;
    q.bind_text(4, &mailbox.mailbox)?;
    q.row()?;
    drop(q);
    prepare_ingest(db)?;
    db.exec(c"COMMIT")
}

/// Only the original publisher's transaction may extend this positively verified
/// registered layout. Opening a v3/v4 page or reconciling flags does not upgrade it.
fn prepare_ingest(db: &Db) -> Result<(), String> {
    reconcile::upgrade(db)?;
    let version = scalar(db, c"PRAGMA user_version")?;
    repair::verify(db, version)?;
    if version == 4 {
        db.exec(c"ALTER TABLE imap_messages ADD COLUMN has_attachments INTEGER; PRAGMA user_version=5")?;
    }
    Ok(())
}

fn count(db: &Db, epoch: u32) -> Result<usize, String> {
    let q = db.prepare(c"SELECT count(*) FROM imap_messages WHERE epoch=?")?;
    q.bind_int(1, epoch.into())?;
    if !q.row()? {
        return Err("Missing IMAP mirror count.".into());
    }
    usize::try_from(q.integer(0)).map_err(|_| "Invalid IMAP mirror count.".to_owned())
}
fn retire(db: &Db, epoch: u32) -> Result<(), String> {
    let q = db.prepare(c"DELETE FROM imap_messages WHERE epoch=?")?;
    q.bind_int(1, epoch.into())?;
    q.row()?;
    Ok(())
}

/// No DB transaction or write lock spans network I/O. The transport must
/// already be authenticated as the registered mailbox owner.
#[cfg(test)]
pub fn sync_authenticated_buffered<S: Read + Write>(
    profile: &Path,
    mailbox: &Mailbox,
    stream: &mut BufReader<S>,
) -> Result<PageReport, String> {
    sync_bound(profile, &Registration::matching(profile, mailbox)?, stream)
}

pub(super) fn sync_bound<S: Read + Write>(
    profile: &Path, target: &Registration, stream: &mut BufReader<S>,
) -> Result<PageReport, String> {
    let db = open_registered(profile)?.ok_or("No registered desktop IMAP mirror.")?;
    target.check_file(&db, profile)?;
    let (bound, before) = bounded_registration(&db, scalar(&db, c"PRAGMA user_version")?, false)?
        .ok_or(REPLACED)?;
    if bound != target.mailbox || before.instance != target.instance {
        return Err("The session does not match the registered IMAP mailbox.".into());
    }
    let checkpoint = (before.epoch != 0).then_some(Checkpoint {
        uid_validity: before.epoch,
        through_uid: before.through,
    });
    target.check_file(&db, profile)?;
    let page = imap::fetch_buffered_page(stream, &bound.mailbox, checkpoint)
        .map_err(|e| format!("Cannot fetch IMAP mail: {e}"))?;
    const STALE: &str = "IMAP mirror changed during the fetch. Retry from its current checkpoint.";
    if page.caught_up
        && before.active == page.uid_validity
        && before.epoch == page.uid_validity
        && before.through == page.through_uid
        && page.messages.is_empty()
    {
        if read(&db)? != (bound, before) {
            return Err(STALE.into());
        }
        target.check_file(&db, profile)?;
        return Ok(PageReport {
            added: 0,
            removed: 0,
            caught_up: true,
        });
    }
    // Decode excerpts before reserving the SQLite writer. A missing entry is
    // distinct from the persisted empty result of a complete message.
    let mut excerpts = bound.mailbox.eq_ignore_ascii_case("INBOX").then(|| {
        // This is a total byte budget across the page, not per message.
        let mut budget = 256 * 1024;
        page.messages
            .iter()
            .map(|msg| msg.body_complete.then(|| message::prepare_inbox(&msg.body, &mut budget)))
            .collect::<Vec<_>>()
    });
    drop(db);
    let db = Db::open(profile)?;
    target.check_file(&db, profile)?;
    if !owned(&db)? {
        return Err(STALE.into());
    }
    db.exec(c"BEGIN IMMEDIATE")?;
    let result = (|| {
        target.check_file(&db, profile)?;
        if !owned(&db)? || read(&db)? != (bound, before) {
            return Err(STALE.into());
        }
        prepare_ingest(&db)?;
        let write_excerpt = if excerpts.as_ref().is_some_and(|values| values.iter().any(Option::is_some))
            && inbox_excerpt::initialize(&db)?
        {
            Some(db.prepare(c"INSERT INTO imap_inbox_excerpts(id,excerpt) VALUES(?,?)")?)
        } else {
            None
        };
        let epoch = page.uid_validity;
        if before.epoch != epoch && before.epoch != before.active {
            if epoch == before.active {
                return Err("The server returned to an obsolete UIDVALIDITY. The previous mailbox was preserved.".into());
            }
            // A third epoch supersedes an unpublished, incomplete replacement.
            retire(&db, before.epoch)?;
        }
        let mut added = page.messages.len();
        let q=db.prepare(c"INSERT INTO imap_messages(epoch,uid,flags,subject,raw,complete,text_start,decoded,html,sender,has_attachments) VALUES(?,?,?,?,?,?,?,?,?,?,?)")?;
        for (index, msg) in page.messages.iter().enumerate() {
            let mut inbox = excerpts.as_mut().and_then(|values| values[index].take());
            let body = if msg.body_complete { message::parse_cached(&msg.body, inbox.as_mut()) }
                else { message::parse(&msg.body) };
            q.bind_int(1, epoch.into())?;
            q.bind_int(2, msg.uid.into())?;
            q.bind_int(3, msg.flags.into())?;
            q.bind_text(4, &body.subject)?;
            q.bind_blob(5, &msg.body)?;
            q.bind_int(6, msg.body_complete.into())?;
            match body.attachment_presence {
                Some(present) => q.bind_int(11, i64::from(present))?,
                None => q.bind_null(11)?,
            }
            // Large messages store headers only. For complete messages store
            // the original octets once if the displayed text is their suffix.
            q.bind_int(9, i64::from(body.html.is_some()))?;
            if let Some(sender) = body.sender.as_deref() {
                q.bind_text(10, sender)?;
            }
            if let Some(text) = body.html.or(body.text).filter(|_| msg.body_complete) {
                if msg.body.ends_with(text.as_bytes()) {
                    q.bind_int(7, (msg.body.len() - text.len() + 1) as i64)?;
                } else {
                    q.bind_blob(8, text.as_bytes())?;
                }
            }
            q.row()?;
            q.reset()?;
            // The UID may recur in another epoch. Bind metadata to the local
            // message id before any other INSERT can change last_insert_rowid.
            let excerpt = inbox.as_ref().map(|entry| entry.excerpt.as_str());
            let preview = write_excerpt.as_ref().zip(excerpt);
            let message_id = if body.authors.is_empty() && preview.is_none() {
                None
            } else {
                Some(db.last_inserted_id()?)
            };
            dates::record_insert(&db, msg.date_ms)?;
            if let Some(id) = message_id {
                if !body.authors.is_empty() {
                    crate::sync::author_store::insert(&db, id, &body.authors)?;
                }
                if let Some((write, text)) = preview {
                    write.bind_int(1, id)?;
                    write.bind_text(2, text)?;
                    write.row()?;
                    write.reset()?;
                }
            }
        }
        let mut active = before.active;
        let mut removed = 0;
        if active == 0 {
            active = epoch;
        } else if active != epoch {
            if page.caught_up {
                removed = count(&db, active)?;
                added = count(&db, epoch)?;
                retire(&db, active)?;
                active = epoch;
            } else {
                added = 0;
            }
        }
        let update = db.prepare(c"UPDATE remote SET active=?,epoch=?,through_uid=? WHERE id=1")?;
        update.bind_int(1, active.into())?;
        update.bind_int(2, epoch.into())?;
        update.bind_int(3, page.through_uid.into())?;
        update.row()?;
        reconcile::advance_view(&db)?;
        target.check(&db, profile)?;
        db.exec(c"COMMIT")?;
        Ok(PageReport {
            added,
            removed,
            caught_up: page.caught_up,
        })
    })();
    if result.is_err() {
        let _ = db.exec(c"ROLLBACK");
    }
    result
}

#[cfg(test)]
#[path = "imap_mirror_tests.rs"]
mod tests;

#[cfg(test)]
mod author_tests;
