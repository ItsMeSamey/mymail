//! One desktop synchronization pass. The operating system owns worker activation.
//! Explicit read-only Maildir and IMAP sources are mirrored in isolated profiles.
//! Each IMAP pass refreshes one bounded set of known UIDs and imports new mail.
//! Foreign account databases stay untouched.
mod author_store;
pub(crate) mod desktop;
pub(crate) use author_store::{typed_author_mirror, AuthorMirror};
mod imap;
mod imap_admission;
mod imap_mirror;
mod vault;
pub(crate) use vault::Credentials;
pub(crate) use imap_mirror::ImapSetup;
pub(crate) use imap_mirror::{folder_view_ddl as imap_folder_view_ddl, imap_page_layout, owns_imap_inbox_preview, owns_imap_header_source,
    owns_selected_body_cache, APPLICATION_ID as IMAP_APPLICATION_ID};
mod maildir;
pub(crate) use maildir::{PASSED, REPLIED};
pub(crate) const MESSAGE_FLAG_MASK: u8 = PASSED | REPLIED | maildir::SEEN | maildir::TRASHED | maildir::DRAFT | maildir::FLAGGED;
mod message;
pub(crate) use message::{cached_reader_images, cached_reader_projection};
pub(crate) use message::{forward_subject, reader_subject, cached_recipients, cached_reply, draft_reply, maildir_import_reply, selected_imap_excerpt, disclose_envelope, original_reply_people, HeaderBlock};
mod message_date;
pub(crate) use message_date::header_value as date_header_millis;
#[cfg(test)]
mod multipart_store_tests;
mod reconcile_lock;
pub(crate) mod sqlite;
pub(crate) enum CachedBody { Maildir, ImapDecoded, ImapRepair, ImapWire }

/// Read-only; caller pins the positively identified mirror and selected row
/// for the entire synchronous call. Never takes ownership of its connection.
pub(crate) unsafe fn preview_prefix(
    handle: *mut std::ffi::c_void, source: CachedBody, id: i64, limit: usize,
) -> Result<Vec<u8>, String> {
    let (table, column) = match source {
        CachedBody::Maildir => (c"maildir_bodies", c"body"),
        CachedBody::ImapDecoded => (c"imap_messages", c"decoded"),
        CachedBody::ImapRepair => (c"imap_repaired_bodies", c"body"),
        CachedBody::ImapWire => (c"imap_messages", c"raw"),
    };
    unsafe { sqlite::Db::with_borrowed(handle, |db| db.blob_prefix(table, column, id, limit)) }
}
mod store;

/// Admission evidence from the same database as the displayed folder page.
/// Changes to IMAP flags/UID epochs aren't changes of configured source.
#[derive(Clone, Debug, PartialEq, Eq)]
// Store the native registration units: Path equality discards trailing
// separators and "." components, which would alias different database values.
pub(crate) enum RefreshSource { LocalAccount, Maildir(std::sync::Arc<std::ffi::OsStr>), Imap { mailbox: imap_mirror::Mailbox, instance: i64, current_layout: bool } }

#[derive(Clone, Copy, Eq, PartialEq)]
pub(crate) enum SourceScope { All, Offline, ActivePicker }

/// The caller owns and pins this read-only Store; no path or provider is opened.
pub(crate) unsafe fn foreground_source(handle: *mut std::ffi::c_void, scope: SourceScope) -> Result<Option<RefreshSource>, String> {
    unsafe { sqlite::Db::with_borrowed(handle, |db| {
        let id = db.prepare(c"PRAGMA application_id")?;
        if !id.row()? { return Ok(None); }
        match id.integer(0) {
            store::APPLICATION_ID if scope != SourceScope::Offline => Ok(store::foreground_registration(db, scope==SourceScope::ActivePicker)?
                .map(|source| RefreshSource::Maildir(source.into_os_string().into()))),
            imap_mirror::APPLICATION_ID if scope != SourceScope::Offline => Ok(imap_mirror::foreground_registration(db, scope == SourceScope::ActivePicker)?
                .map(|(mailbox, instance, version)| RefreshSource::Imap { mailbox, instance, current_layout: version == imap_mirror::CURRENT_VERSION })),
            // An ordinary Android storage database owns physical folder/message tables,
            // not a view which could impersonate a configured native mirror.
            0 => {
                let q = db.prepare(c"SELECT
                    (SELECT count(*) FROM main.sqlite_master WHERE type='table' AND name COLLATE NOCASE IN ('folders','messages'))=2
                    AND (SELECT count(*) FROM pragma_table_info('folders','main') WHERE name COLLATE NOCASE IN ('id','name','server_id','visible'))=4
                    AND (SELECT count(*) FROM pragma_table_info('messages','main') WHERE name COLLATE NOCASE IN ('id','folder_id','subject','date','empty','deleted'))=6")?;
                Ok((q.row()? && q.integer(0)==1).then_some(RefreshSource::LocalAccount))
            }
            _ => Ok(None),
        }
    }) }
}

pub(crate) use store::{owns_maildir_inbox_preview, owns_maildir_forward_cache, owns_maildir_recipient_cache, capture_manual_maildir_target, first_scan_source, retry_first_maildir_scan, FirstMaildirScan, ManualMaildirTarget, RegisteredMaildir};
/// The reader pins the current folder snapshot. This is label authority only:
/// unsupported registrations keep their stored names and remain readable.
pub(crate) unsafe fn owns_folder_inbox(handle: *mut std::ffi::c_void) -> bool {
    unsafe { sqlite::Db::with_borrowed(handle, |db| {
        let id = db.prepare(c"PRAGMA application_id")?;
        if !id.row()? { return Ok(false); }
        match id.integer(0) {
            store::APPLICATION_ID => store::owns_folder_inbox(db),
            imap_mirror::APPLICATION_ID => imap_mirror::owns_folder_inbox(db),
            _ => Ok(false),
        }
    }) }.unwrap_or(false)
}
pub(crate) mod tls;

use std::fs;
use std::path::{Path, PathBuf};

/// Capture on the UI thread, consume on the existing finite background job.
/// Never turn a withdrawn or replaced registration into a generic path scan.
pub(crate) struct ManualRefresh {
    pub(crate) file: std::sync::Arc<fs::File>,
    pub(crate) source: RefreshSource,
    pub(crate) selected: Option<ManualMaildirTarget>,
}

impl RefreshSource {
    pub(crate) fn manages_password(&self) -> bool {
        matches!(self, Self::Imap { mailbox, instance, current_layout: true }
            if vault::uses_password(mailbox, *instance) == Ok(true))
    }
}

impl ManualRefresh {
    pub(crate) fn change_password(&self, profile: &Path, next: Option<&Credentials>) -> Result<(), String> {
        let RefreshSource::Imap { mailbox, instance, current_layout: true } = &self.source else {
            return Err(crate::store::SOURCE_CHANGED.into());
        };
        let target = imap_mirror::Registration {
            file: self.file.clone(), mailbox: mailbox.clone(), instance: *instance,
        };
        let key = vault::Key::for_profile(&self.file, mailbox, *instance)?;
        let _guard = reconcile_lock::try_acquire(profile, *instance)?;
        target.current(profile)?;
        key.change(next, || target.current(profile).is_ok())?;
        target.current(profile)
    }

    pub(crate) fn run(&self, profile: &Path) -> Result<Outcome, String> {
        match &self.source {
            RefreshSource::LocalAccount => Err("A local account cannot be synchronized.".into()),
            RefreshSource::Maildir(source) => store::apply_held(profile, Path::new(source.as_ref()),
                self.selected.as_ref(), &self.file),
            RefreshSource::Imap { mailbox, instance, .. } => run_registered(profile, &imap_mirror::Registration {
                file: self.file.clone(), mailbox: mailbox.clone(), instance: *instance,
            }, true),
        }
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum Outcome {
    NotConfigured,
    Synced {
        added: usize,
        updated: usize,
        removed: usize,
    },
    /// A bounded sync pass committed its progress; an explicit sync can continue.
    MoreAvailable {
        added: usize,
        updated: usize,
        removed: usize,
    },
}

pub(crate) struct RefreshError {
    pub message: String,
    pub maildir_registered: bool,
}

/// A rejected picker result cannot authorize reopening whatever database now
/// occupies the profile path. Retain the registration result across the scan.
#[cfg(test)]
pub(crate) fn refresh_selected<T>(profile: &Path, source: Option<&Path>, scan: impl FnOnce(Option<&RegisteredMaildir>) -> Result<T, String>)
    -> Result<T, RefreshError>
{
    let chosen = source.map(|source| {
        store::register_selected(profile, maildir_destination(profile, source)?)
    }).transpose().map_err(|message| RefreshError { message, maildir_registered: false })?;
    let result = scan(chosen.as_ref());
    let registered = chosen.as_ref().is_some_and(|r| r.is_current(profile));
    if chosen.is_some() && !registered && result.is_ok() {
        return Err(RefreshError { message: "The selected Maildir registration changed.".into(), maildir_registered: false });
    }
    result.map_err(|message| RefreshError { message, maildir_registered: registered })
}

/// Register the source only after the user selects a Maildir and destination.
/// The mirror database must live outside that directory so it cannot index itself.
pub fn configure_maildir(profile: &Path, source: &Path) -> Result<(), String> {
    store::register(profile, &maildir_destination(profile, source)?)
}

fn maildir_destination(profile: &Path, source: &Path) -> Result<PathBuf, String> {
    let source = source
        .canonicalize()
        .map_err(|_| "Cannot open the selected Maildir.".to_owned())?;
    for subdir in ["cur", "new", "tmp"] {
        if !fs::symlink_metadata(source.join(subdir))
            .map(|info| info.file_type().is_dir())
            .unwrap_or(false)
        {
            return Err("Choose a Maildir containing cur, new and tmp directories.".to_owned());
        }
    }
    let parent = profile
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or(Path::new("."));
    if profile.file_name().is_none() {
        return Err("Choose a file for the desktop Mail profile.".to_owned());
    }
    if !parent.is_dir()
        && parent
            .components()
            .any(|c| c == std::path::Component::ParentDir)
    {
        return Err("Choose an existing directory or a path without parent traversal.".into());
    }
    // Validate the closest existing ancestor before creating a new profile directory.
    let ancestor = parent
        .ancestors()
        .find(|p| p.exists())
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or(Path::new("."));
    let ancestor = ancestor
        .canonicalize()
        .map_err(|_| "Cannot locate the profile directory.".to_owned())?;
    if ancestor.starts_with(&source) {
        return Err("The desktop profile must be outside its Maildir.".to_owned());
    }
    fs::create_dir_all(parent)
        .map_err(|_| "Cannot create the desktop profile directory.".to_owned())?;
    if parent
        .canonicalize()
        .map_err(|_| "Cannot locate the profile directory.".to_owned())?
        .starts_with(&source)
    {
        return Err("The desktop profile must be outside its Maildir.".to_owned());
    }
    Ok(source)
}

/// Prepare existing *owned* desktop mirror views before opening the read-only
/// reader. Never creates a missing profile or writes a foreign account.
pub fn prepare_profile(profile: &Path) -> Result<(), String> {
    store::prepare_reader(profile)
}

pub fn source_path(profile: &Path) -> Result<Option<PathBuf>, String> {
    store::source(profile)
}

/// Register a dedicated, read-only IMAP mirror, never an existing account
/// database. The account label is not a credential.
pub fn configure_imap(
    profile: &Path,
    host: &str,
    port: u16,
    account: &str,
    mailbox: &str,
) -> Result<(), String> {
    imap_mirror::register(
        profile,
        &imap_mirror::Mailbox {
            host: host.to_owned(),
            port,
            account: account.to_owned(),
            mailbox: crate::imap_name::registration(mailbox)?,
        },
    )
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Refresh { Manual, Automatic }

pub fn run_pending(profile: &Path) -> Result<Outcome, String> {
    run_pending_selected(profile, None)
}

pub(crate) fn run_pending_selected(profile: &Path, target: Option<&ManualMaildirTarget>) -> Result<Outcome, String> {
    run_pass(profile, Refresh::Manual, target)
}

pub(crate) fn run_automatic(profile: &Path) -> Result<Outcome, String> {
    run_pass(profile, Refresh::Automatic, None)
}

fn run_pass(profile: &Path, refresh: Refresh, target: Option<&ManualMaildirTarget>) -> Result<Outcome, String> {
    if let Some(source) = source_path(profile)? {
        return store::apply_selected(profile, &source, refresh, target);
    }
    let Some(target) = imap_mirror::Registration::capture(profile)? else {
        return Ok(Outcome::NotConfigured);
    };
    run_registered(profile, &target, false)
}

fn password_policy(target: &imap_mirror::Registration, from_window: bool) -> Result<bool, String> {
    let password = vault::uses_password(&target.mailbox, target.instance)?;
    if password && !from_window {
        return Err("This IMAP account requires Check mail in the desktop window.".into());
    }
    Ok(password)
}

fn run_registered(profile: &Path, target: &imap_mirror::Registration, from_window: bool) -> Result<Outcome, String> {
    let mailbox = &target.mailbox;
    let password = password_policy(target, from_window)?;
    // Only an ordinary sync pass repairs historical bodies, never profile
    // open or reader paint. A subsequent connection failure cannot roll back
    // local recovery, and the repair never adds a provider request.
    let repair = imap_mirror::repair_bound(profile, target)?;
    target.current(profile)?;
    let tls = tls::connect(
        &mailbox.host,
        mailbox.port,
        std::time::Duration::from_secs(10),
    )
    .map_err(|e| format!("Cannot connect to the registered IMAP server: {e}"))?;
    // Never look up an entry for imported labels, PREAUTH accounts, CLI
    // sync, background tasks, or an unverified/rejected TLS connection.
    let result = if password {
        let key = vault::Key::for_profile(&target.file, mailbox, target.instance)?;
        run_session(profile, target, tls, Some(imap_admission::Method::AppPassword(&mut || key.response())))?
    } else {
        run_session(profile, target, tls, None)?
    };
    // The same UID could receive a local body and a remote flags update.
    // Do not double count it as two provider changes.
    Ok(match result {
        Outcome::Synced { added, updated, removed } if repair.more =>
            Outcome::MoreAvailable { added, updated, removed },
        other => other,
    })
}

#[cfg(test)]
fn run_imap_pass<S: std::io::Read + std::io::Write>(
    profile: &Path,
    mailbox: &imap_mirror::Mailbox,
    tls: S,
    account_session: Option<&mut dyn imap_admission::Xoauth2Session>,
) -> Result<Outcome, String> {
    run_session(profile, &imap_mirror::Registration::matching(profile, mailbox)?, tls,
        account_session.map(imap_admission::Method::OAuth))
}

fn run_session<S: std::io::Read + std::io::Write>(
    profile: &Path,
    target: &imap_mirror::Registration,
    tls: S,
    account_session: Option<imap_admission::Method<'_>>,
) -> Result<Outcome, String> {
    // Hold the same profile-level guard as password changes only through
    // admission. Reconciliation acquires its own guard; do not nest them.
    let bound = matches!(&account_session, Some(imap_admission::Method::AppPassword(_)));
    if bound != vault::uses_password(&target.mailbox, target.instance)? {
        return Err("IMAP sign-in does not match this profile.".into());
    }
    let guard = if bound {
        Some(reconcile_lock::try_acquire(profile, target.instance)?)
    } else { None };
    target.current(profile)?;
    let mut stream = imap_admission::admit_bound(tls, account_session, || target.current(profile).is_ok())
        .map_err(|e| e.to_string())?
        .into_reader();
    drop(guard);
    let flags = imap_mirror::reconcile_bound(profile, target, &mut stream)?;
    let (mut added, updated, mut removed) = (0, flags.updated, flags.removed);
    for _ in 0..8 {
        let page = imap_mirror::sync_bound(profile, target, &mut stream)
            .map_err(|err| if added + updated + removed == 0 {
                err
            } else {
                format!("{err} Changes already committed: {added} added, {updated} updated, {removed} removed.")
            })?;
        added += page.added;
        removed += page.removed;
        if page.caught_up {
            return Ok(if flags.more {
                Outcome::MoreAvailable {
                    added,
                    updated,
                    removed,
                }
            } else {
                Outcome::Synced {
                    added,
                    updated,
                    removed,
                }
            });
        }
    }
    Ok(Outcome::MoreAvailable {
        added,
        updated,
        removed,
    })
}
#[cfg(test)]
mod remote_reconcile_tests;
#[cfg(test)]
mod remote_worker_tests;

#[cfg(test)]
mod integration_tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};

    pub(super) struct Fixture(pub(super) PathBuf);
    impl Fixture {
        pub(super) fn new() -> Self {
            static NEXT: AtomicUsize = AtomicUsize::new(0);
            loop {
                let path = std::env::temp_dir().join(format!(
                    "mail-sync-check-{}-{}",
                    std::process::id(),
                    NEXT.fetch_add(1, Ordering::Relaxed)
                ));
                match fs::create_dir(&path) {
                    Ok(()) => return Self(path),
                    Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists => continue,
                    Err(err) => panic!("fixture directory: {err}"),
                }
            }
        }
        fn maildir(&self) -> PathBuf {
            let dir = self.0.join("mail");
            for name in ["cur", "new", "tmp"] {
                fs::create_dir_all(dir.join(name)).unwrap();
            }
            dir
        }
    }
    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }
    #[test]
    fn worker_opens_real_desktop_reader_and_keeps_identity_on_flag_change() {
        let fixture = Fixture::new();
        let src = fixture.maildir();
        let profile = fixture.0.join("my/mail.db");
        assert_eq!(run_pending(&profile).unwrap(), Outcome::NotConfigured);
        assert!(!profile.exists());
        configure_maildir(&profile, &src).unwrap();
        let raw=b"Subject: Local fixture\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nBody fixture\r\n";
        fs::write(src.join("new/agent123"), raw).unwrap();
        assert_eq!(
            run_pending(&profile).unwrap(),
            Outcome::Synced {
                added: 1,
                updated: 0,
                removed: 0
            }
        );
        let ui = crate::store::Store::open(&profile).unwrap();
        let folder = ui.folders().unwrap()[0].0;
        let (id, subject) = ui.messages(folder).unwrap().pop().unwrap();
        assert_eq!(subject, "Local fixture");
        assert!(ui
            .read_scene(folder, id)
            .unwrap()
            .text
            .contains("Body fixture"));
        assert_eq!(
            run_pending(&profile).unwrap(),
            Outcome::Synced {
                added: 0,
                updated: 0,
                removed: 0
            }
        );
        fs::rename(src.join("new/agent123"), src.join("cur/agent123!2,S")).unwrap();
        assert_eq!(
            run_pending(&profile).unwrap(),
            Outcome::Synced {
                added: 0,
                updated: 1,
                removed: 0
            }
        );
        assert_eq!(ui.messages(folder).unwrap()[0].0, id);
        assert_eq!(fs::read(src.join("cur/agent123!2,S")).unwrap(), raw);
        fs::rename(src.join("new"), src.join("new-offline")).unwrap();
        assert!(run_pending(&profile).is_err());
        assert_eq!(ui.messages(folder).unwrap()[0].0, id);
        fs::rename(src.join("new-offline"), src.join("new")).unwrap();
        fs::remove_file(src.join("cur/agent123!2,S")).unwrap();
        assert_eq!(
            run_pending(&profile).unwrap(),
            Outcome::Synced {
                added: 0,
                updated: 0,
                removed: 1
            }
        );
        assert!(ui.messages(folder).unwrap().is_empty());
    }
    #[test]
    fn invalid_source_and_destination_never_become_managed() {
        let fixture = Fixture::new();
        let src = fixture.maildir();
        let unrelated = fixture.0.join("existing");
        fs::write(&unrelated, b"keep original bytes").unwrap();
        assert!(configure_maildir(&unrelated, &src).is_err());
        assert_eq!(fs::read(&unrelated).unwrap(), b"keep original bytes");
        let nested = src.join("cur/nested/profile.db");
        assert!(configure_maildir(&nested, &src).is_err());
        assert!(!nested.parent().unwrap().exists());
        let indirect = fixture.0.join("spurious/../mail/cur/nested/profile.db");
        assert!(configure_maildir(&indirect, &src).is_err());
        assert!(!fixture.0.join("spurious").exists());
    }
}

/// Recognize only the selected reader transaction, without opens or writes.
///
/// # Safety
/// The caller owns the live connection and pins its read snapshot for the CID
/// lookup. It must not close or concurrently operate on the handle.
pub(crate) unsafe fn recognizes_maildir_cids(handle: *mut std::ffi::c_void) -> Result<bool, String> {
    unsafe { sqlite::Db::with_borrowed(handle, store::owns_cid_schema) }
}

pub(crate) enum MirrorReply { OriginalImap, IngestedMaildir { version: i64 } }

// The caller owns this live connection, pinned on the selected visible row.
// No new connection, source-file lookup, or migration is allowed on disclosure.
pub(crate) unsafe fn mirror_reply(handle: *mut std::ffi::c_void) -> Result<Option<MirrorReply>, String> {
    unsafe { sqlite::Db::with_borrowed(handle, |db| {
        if let Some(kind) = store::reply_schema(db)? { Ok(Some(kind)) }
        else if imap_mirror::owns_reply_schema(db)? { Ok(Some(MirrorReply::OriginalImap)) }
        else { Ok(None) }
    }) }
}
