//! Admission and staging for user-selected local accounts and foreground refresh.
#[path = "imap_login.rs"]
pub(crate) mod login;
use crate::{sync, App, FeedChange, ForegroundRefresh};
use std::{fs::File, io::ErrorKind, path::Path, sync::Arc};
pub(crate) const NOT_LOCAL_ACCOUNT: &str = "Not a compatible offline account database.";

pub(crate) const SOURCE_CHANGED: &str = "The mailbox source changed. Reopen the intended profile.";

/// Retains the original picker admission across the modal UI.
#[derive(Clone)]
pub(crate) struct AccountSwitchSource { file: Arc<File>, source: sync::RefreshSource }

/// A folder chooser can outlive the welcome page or the mailbox that opened it.
// A first-run IMAP setup shares the exact same missing-profile witness.
pub(crate) struct MaildirPickerOrigin {
    visit: u64,
    mailbox: PickerMailbox,
}

enum PickerMailbox {
    Missing(std::path::PathBuf),
    Mounted { file: Arc<File>, source: Option<sync::RefreshSource> },
}

/// Only an explicit Choose Account dialog can witness a replacement.  Normal
/// refresh, startup, and folder/registration commands keep their strict source.
#[derive(Clone)]
pub(crate) struct AccountPickerOrigin {
    mounted: AccountSwitchSource,
    generation: u64,
    replaced_by: Option<Arc<File>>,
}

fn no_companion_files(path: &Path) -> bool {
    // A live or leftover journal/WAL at the rebound name cannot be attributed
    // to either database. Never try to repair, checkpoint, or remove it.
    let Ok(path) = path.canonicalize() else { return false };
    companions_absent(&path)
}

pub(crate) fn companions_absent(path: &Path) -> bool {
    ["-journal", "-wal", "-shm"].into_iter().all(|suffix| {
        let mut name = path.as_os_str().to_owned();
        name.push(suffix);
        std::fs::symlink_metadata(name).is_err_and(|e| e.kind() == ErrorKind::NotFound)
    })
}

impl super::Store {
    /// With no visible folders, no page query will resolve the required message columns.
    pub(crate) fn check_empty_feed_schema(&self) -> super::Result<()> {
        self.prepare(c"SELECT m.id,m.folder_id,m.subject,m.date,m.empty,m.deleted FROM main.messages m LIMIT 0", &[])?;
        Ok(())
    }

    pub(crate) fn foreground_source(&self, scope: sync::SourceScope) -> super::Result<Option<sync::RefreshSource>> {
        let mut pin = self.prepare(c"SELECT 1 FROM main.sqlite_master LIMIT 1", &[])?;
        if !pin.next()? { return Ok(None); }
        unsafe { sync::foreground_source(self.0, scope) }
    }
    pub(crate) fn begin_feed_snapshot(&self) -> super::Result<()> {
        self.prepare(c"BEGIN", &[])?.next().map(|_| ())
    }
    pub(crate) fn end_feed_snapshot(&self, publish: bool) -> super::Result<()> {
        self.prepare(if publish { c"COMMIT" } else { c"ROLLBACK" }, &[])?.next().map(|_| ())
    }
    pub(crate) fn check_foreground_file(&self, held: &std::fs::File, path: &std::path::Path) -> super::Result<()> {
        unsafe { super::check_connection_source(self.0, held, path, true) }
    }
}


impl App {
    pub(crate) fn can_foreground_refresh(&self) -> bool { self.refresh_source.is_some() }

    pub(crate) fn foreground_refresh(&self) -> Result<ForegroundRefresh, String> {
        let Some(published) = &self.refresh_source else { return Ok(ForegroundRefresh::Unavailable); };
        let store = self.store.as_ref().ok_or(SOURCE_CHANGED)?;
        let held = self.source_file.as_deref().ok_or(SOURCE_CHANGED)?;
        store.check_foreground_file(held, &self.profile)?;
        if store.foreground_source(sync::SourceScope::All)?.as_ref() != Some(published) { return Err(SOURCE_CHANGED.into()); }
        store.check_foreground_file(held, &self.profile)?;
        Ok(match published {
            sync::RefreshSource::LocalAccount => ForegroundRefresh::LocalAccount,
            _ => ForegroundRefresh::Registered,
        })
    }

    pub(crate) fn reload_local_account(&mut self, compare_rows: bool) -> Result<FeedChange, String> {
        if self.refresh_source.as_ref() != Some(&sync::RefreshSource::LocalAccount) { return Err(SOURCE_CHANGED.into()); }
        let held = self.source_file.clone().ok_or(SOURCE_CHANGED)?;
        self.store.as_ref().ok_or(SOURCE_CHANGED)?.check_foreground_file(&held, &self.profile)?;
        let next = Self::stage_local_account(&self.profile, held, Some(self),sync::SourceScope::Offline)?;
        Ok(self.install_reload(next, true, compare_rows))
    }

    // A background pass cannot authorize a new account at publication time.
    // Do not call open_selected (which prepares by path) on a worker completion.
    pub(crate) fn publish_refresh(&mut self, owner: Option<&sync::desktop::Owner>) -> Result<FeedChange, String> {
        let owner = owner.ok_or(SOURCE_CHANGED)?;
        if self.profile.as_os_str() != owner.profile.as_os_str() { return Err(SOURCE_CHANGED.into()); }
        let previous = if owner.created {
            if !self.profile_missing || self.source_file.is_some() { return Err(SOURCE_CHANGED.into()); }
            None
        } else {
            if !self.source_file.as_ref().is_some_and(|held| Arc::ptr_eq(held, &owner.file))
                || self.refresh_source.as_ref() != Some(&owner.source) {
                return Err(SOURCE_CHANGED.into());
            }
            Some(&*self)
        };
        let next = Self::stage_local_account(&self.profile, owner.file.clone(), previous, sync::SourceScope::ActivePicker)?;
        // A successful foreground pass can upgrade an older IMAP cache, but
        // a new mailbox or incarnation is never an upgrade of this source.
        let mut expected = owner.source.clone();
        if let sync::RefreshSource::Imap { current_layout, .. } = &mut expected { *current_layout = true; }
        if next.refresh_source.as_ref() != Some(&expected) { return Err(SOURCE_CHANGED.into()); }
        let same = !owner.created && owner.source == expected;
        Ok(self.install_reload(next, same, true))
    }

    pub(crate) fn offers_imap_setup(&self) -> bool {
        self.profile_missing && self.can_choose_initial_account() && self.store.is_none()
    }

    /// Only a live form for a missing profile may create a mirror. Follow
    /// the actual newly published file, not a second path-only picker open.
    pub(crate) fn stage_imap_setup(&self, origin: &MaildirPickerOrigin, setup: sync::ImapSetup)
        -> Result<Option<Self>, String>
    {
        if !self.offers_imap_setup() || !self.maildir_picker_current(origin)? { return Ok(None); }
        let (file, expected) = setup.create(&self.profile)?;
        self.stage_created_mirror(file, expected).map(Some)
    }

    fn stage_created_mirror(&self, file: Arc<File>, expected: sync::RefreshSource) -> Result<Self, String> {
        let mut next = Self::stage_local_account(&self.profile, file, None, sync::SourceScope::ActivePicker)?;
        if next.refresh_source.as_ref() != Some(&expected)
            || !next.account_switch_source().is_some_and(|target| next.switch_target_current(&target)) {
            return Err(SOURCE_CHANGED.into());
        }
        next.startup.generation = self.startup.generation.wrapping_add(1);
        next.reader_generation = self.reader_generation.wrapping_add(1);
        Ok(next)
    }

    pub(crate) fn maildir_picker_origin(&self) -> Option<MaildirPickerOrigin> {
        let mailbox = if self.profile_missing {
            PickerMailbox::Missing(self.profile.clone())
        } else {
            // The existing Maildir chooser is also offered for usable older
            // or unregistered stores. Keep their file, not an unbound wildcard.
            PickerMailbox::Mounted { file: self.source_file.clone()?, source: self.refresh_source.clone() }
        };
        Some(MaildirPickerOrigin { visit: self.reader_generation, mailbox })
    }

    /// A retired visit gets no feedback; a still-mounted but changed source
    /// gets the normal source-changed notice. No directory is selected here.
    pub(crate) fn maildir_picker_current(&self, origin: &MaildirPickerOrigin) -> Result<bool, &'static str> {
        if self.reader_generation != origin.visit { return Ok(false); }
        let current = match &origin.mailbox {
            PickerMailbox::Missing(path) => {
                if self.profile != *path || !self.profile_missing { return Ok(false); }
                path.symlink_metadata().is_err_and(|e| e.kind() == ErrorKind::NotFound)
            }
            PickerMailbox::Mounted { file, source } => {
                if !self.source_file.as_ref().is_some_and(|held| Arc::ptr_eq(held, file)) { return Ok(false); }
                let scope = if self.switchable_source().is_some() { sync::SourceScope::ActivePicker } else { sync::SourceScope::All };
                self.mounted_source_current(file, source.as_ref(), scope)
            }
        };
        current.then_some(true).ok_or(SOURCE_CHANGED)
    }

    fn switchable_source(&self) -> Option<&sync::RefreshSource> {
        self.refresh_source.as_ref().filter(|source| self.store.is_some()
            && !matches!(source, sync::RefreshSource::Imap { current_layout: false, .. }))
    }

    pub(crate) fn account_switch_source(&self) -> Option<AccountSwitchSource> {
        Some(AccountSwitchSource { file: self.source_file.clone()?, source: self.switchable_source()?.clone() })
    }

    pub(crate) fn switch_source_current(&self, expected: &AccountSwitchSource) -> bool {
        self.mounted_source_current(&expected.file, Some(&expected.source), sync::SourceScope::ActivePicker)
    }

    fn mounted_source_current(&self, file: &Arc<File>, source: Option<&sync::RefreshSource>, scope: sync::SourceScope) -> bool {
        let (Some(held), Some(store)) = (&self.source_file, &self.store) else { return false };
        Arc::ptr_eq(held, file) && self.refresh_source.as_ref() == source
            && store.check_foreground_file(held, &self.profile).is_ok()
            && store.foreground_source(scope).is_ok_and(|now| now.as_ref() == source)
            && store.check_foreground_file(held, &self.profile).is_ok()
    }

    /// A staged target also owns the displayed snapshot. An active epoch can
    /// roll over without changing the configured IMAP mailbox or its instance.
    pub(crate) fn switch_target_current(&self, expected: &AccountSwitchSource) -> bool {
        self.switch_source_current(expected) && self.store.as_ref().is_some_and(|store|
            store.data_version().is_ok_and(|version| version == self.startup.version))
    }

    pub(crate) fn account_picker_origin(&self) -> Option<AccountPickerOrigin> {
        let mounted = self.account_switch_source()?;
        let mut origin = AccountPickerOrigin { mounted, generation: self.reader_generation, replaced_by: None };
        if self.switch_source_current(&origin.mounted) { return Some(origin); }
        let occupant = Self::open_selected_file(&self.profile).ok()?;
        if crate::draft::same_open_file(&origin.mounted.file, &occupant).ok()? { return None; }
        origin.replaced_by = Some(Arc::new(occupant));
        self.picker_origin_current(&origin).then_some(origin)
    }

    pub(crate) fn picker_origin_current(&self, origin: &AccountPickerOrigin) -> bool {
        if self.reader_generation != origin.generation { return false; }
        match &origin.replaced_by {
            None => self.switch_source_current(&origin.mounted),
            Some(occupant) => self.store.is_some()
                && self.source_file.as_ref().is_some_and(|file| Arc::ptr_eq(file, &origin.mounted.file))
                && self.refresh_source.as_ref() == Some(&origin.mounted.source)
                && no_companion_files(&self.profile)
                && crate::draft::still_at(occupant, &self.profile).unwrap_or(false),
        }
    }

    /// Stage the explicitly chosen account without mutating the mounted view.
    pub(crate) fn open_picked_account(&self, origin: &AccountPickerOrigin, path: &Path) -> Result<Option<Self>, String> {
        if !self.picker_origin_current(origin) { return Err(SOURCE_CHANGED.into()); }
        let file = Self::open_selected_file(path)?;
        if crate::draft::same_open_file(&origin.mounted.file, &file).map_err(|_| SOURCE_CHANGED)? {
            if origin.replaced_by.is_some() || !crate::draft::still_at(&file, path).map_err(|_| SOURCE_CHANGED)?
                || !self.picker_origin_current(origin) { return Err(SOURCE_CHANGED.into()); }
            return Ok(None);
        }
        // Do not open another hard-link spelling of the displaced pathname's
        // new occupant: SQLite would derive a different journal filename.
        if let Some(occupant) = &origin.replaced_by {
            if crate::draft::same_open_file(occupant, &file).map_err(|_| SOURCE_CHANGED)?
                && path.canonicalize().map_err(|_| SOURCE_CHANGED)? != self.profile.canonicalize().map_err(|_| SOURCE_CHANGED)? {
                return Err(SOURCE_CHANGED.into());
            }
        }
        self.stage_chosen_account(path, file, Some(origin)).map(Some)
    }

    #[cfg(test)]
    pub(crate) fn open_another_account(&self, expected: &AccountSwitchSource, path: &Path) -> Result<Option<Self>, String> {
        self.open_picked_account(&AccountPickerOrigin {
            mounted: expected.clone(), generation: self.reader_generation, replaced_by: None,
        }, path)
    }

    /// Explicit picker admission only. The startup path may have appeared since
    /// launch; it is not the selection unless the user actually chose that path.
    pub(crate) fn open_existing_account(&self, path: &Path) -> Result<Self, String> {
        if !self.can_choose_initial_account() {
            return Err("This window is no longer waiting for an account database.".into());
        }
        self.stage_chosen_account(path, Self::open_selected_file(path)?, None)
    }

    fn open_selected_file(path: &Path) -> Result<File,String> {
        let invalid = "Choose an existing account database file.";
        match std::fs::metadata(path) {
            Ok(meta) if meta.is_file() => (),
            Ok(_) => return Err(invalid.into()),
            Err(e) if e.kind() == ErrorKind::NotFound => return Err(invalid.into()),
            Err(_) => return Err("Unable to access the selected account database.".into()),
        }
        let file = super::open_file_witness(path).map_err(|_| "Unable to open the selected account database.")?;
        if !file.metadata().map_err(|_| "Unable to inspect the selected account database.")?.is_file() {
            return Err(invalid.into());
        }
        Ok(file)
    }

    fn stage_chosen_account(&self, path: &Path, file: File, previous: Option<&AccountPickerOrigin>) -> Result<Self,String> {
        let mut next = Self::stage_local_account(path, Arc::new(file), None, sync::SourceScope::ActivePicker)?;
        if previous.is_some_and(|origin| !self.picker_origin_current(origin))
            || !next.account_switch_source().is_some_and(|target| next.switch_target_current(&target)) {
            return Err(SOURCE_CHANGED.into());
        }
        next.startup.generation = self.startup.generation.wrapping_add(1);
        next.reader_generation = self.reader_generation.wrapping_add(1);
        Ok(next)
    }

    fn stage_local_account(path: &Path, file: Arc<File>, previous: Option<&Self>, scope: sync::SourceScope) -> Result<Self, String> {
        let store = super::Store::open_local_snapshot(path, &file)?;
        let mut next = Self::empty(path);
        next.read_mailbox(store, previous, &file, scope)?;
        next.source_file = Some(file);
        Ok(next)
    }

    pub(crate) fn manual_request(&self) -> Result<sync::ManualRefresh, String> {
        Ok(sync::ManualRefresh {
            file: self.source_file.clone().ok_or(SOURCE_CHANGED)?,
            source: self.refresh_source.clone().ok_or(SOURCE_CHANGED)?,
            selected: if matches!(self.refresh_source.as_ref(), Some(sync::RefreshSource::Maildir(_))) {
                self.manual_refresh_target()
            } else { None },
        })
    }

    pub(crate) fn manual_refresh_target(&self) -> Option<sync::ManualMaildirTarget> {
        let key = self.reader_header_key()?;
        self.open_reader_row()?;
        let store = self.store.as_ref()?;
        let held = self.source_file.as_ref()?;
        store.check_source(held, &self.profile).ok()?;
        let target = {
            // Keep a real main-database read transaction while checking both the
            // feed revision and the selected identity against its registered mirror.
            let mut pin = store.prepare(c"SELECT 1 FROM main.sqlite_master LIMIT 1", &[]).ok()?;
            if !pin.next().ok()? { return None; }
            store.check_page_version().ok()?;
            // The UI Store owns the live handle and pin for this synchronous read.
            unsafe {
                sync::capture_manual_maildir_target(store.0, held, &self.profile, key.folder, key.id)
            }.ok()??
        };
        // A WAL writer can commit while our snapshot is pinned.
        store.check_page_version().ok()?;
        store.check_source(held, &self.profile).ok()?;
        Some(target)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;
    use std::fs;

    #[test]
    fn setup_is_local_only_and_requires_the_original_missing_profile() {
        let f = Fixture::new();
        let path = f.path();
        let mut welcome = App::open(&path);
        let setup = || sync::ImapSetup::parse("mail.example.invalid", "993", "Example", "A&B").unwrap();
        let retired = welcome.maildir_picker_origin().unwrap();
        welcome.reload();
        assert!(welcome.stage_imap_setup(&retired, setup()).unwrap().is_none());
        assert!(!path.exists());
        let origin = welcome.maildir_picker_origin().unwrap();
        let next = welcome.stage_imap_setup(&origin, setup()).unwrap().unwrap();
        assert!(next.messages.is_empty() && !next.offers_imap_setup());
        assert!(matches!(next.manual_request().unwrap().source,
            sync::RefreshSource::Imap { mailbox, current_layout: true, .. }
            if mailbox.mailbox == "A&-B" && mailbox.account == "Example" && mailbox.port == 993));
        assert!(welcome.stage_imap_setup(&origin, setup()).is_err());
        assert!(setup().create(&path).is_err()); // not even the exact same registration
        assert!(matches!(next.foreground_refresh(), Ok(ForegroundRefresh::Registered)));
    }

    #[test]
    fn setup_rejects_unusable_fields_and_leftover_sqlite_sidecars() {
        for (host, port, label, folder) in [
            ("mail.invalid", "0", "Example", "INBOX"),
            ("mail.invalid", "65536", "Example", "INBOX"),
            ("https://mail.invalid", "993", "Example", "INBOX"),
            ("mail.invalid", "993", " ", "INBOX"),
            ("mail.invalid", "993", "Example", "foo\nbar"),
        ] {
            assert!(sync::ImapSetup::parse(host, port, label, folder).is_err());
        }
        let f = Fixture::new();
        let path = f.path();
        let welcome = App::open(&path);
        let mut sidecar = path.as_os_str().to_owned();
        sidecar.push("-wal");
        fs::write(&sidecar, b"unrelated").unwrap();
        let setup = sync::ImapSetup::parse("mail.invalid", "993", "Example", "INBOX").unwrap();
        assert!(welcome.stage_imap_setup(&welcome.maildir_picker_origin().unwrap(), setup).is_err());
        assert_eq!(fs::read(&sidecar).unwrap(), b"unrelated");
        assert!(!path.exists());
    }

    #[test]
    fn folder_response_belongs_to_the_original_welcome_or_mounted_mailbox() {
        let a = Fixture::new();
        let b = Fixture::new();
        let path = a.path();
        let mut welcome = App::open(&path);
        let opened = welcome.maildir_picker_origin().unwrap();
        assert_eq!(welcome.maildir_picker_current(&opened), Ok(true));
        assert_eq!(App::open(&b.path()).maildir_picker_current(&opened), Ok(false));
        welcome.reload();
        assert_eq!(welcome.maildir_picker_current(&opened), Ok(false));
        let next = welcome.maildir_picker_origin().unwrap();
        assert_eq!(welcome.maildir_picker_current(&next), Ok(true));

        a.populate(); // Another window filled what was a missing path.
        assert_eq!(welcome.maildir_picker_current(&next), Err(SOURCE_CHANGED));
        let local = App::open(&path);
        let local_visit = local.maildir_picker_origin().unwrap();
        assert_eq!(local.maildir_picker_current(&local_visit), Ok(true));
        assert_eq!(local.maildir_picker_current(&next), Ok(false));
        b.populate();
        let other = App::open(&b.path());
        assert_eq!(other.reader_generation, local.reader_generation);
        assert_eq!(other.maildir_picker_current(&local_visit), Ok(false));
        // Same mounted file, but not the original physical message store.
        a.exec(c"ALTER TABLE messages RENAME TO saved_messages;
            CREATE VIEW messages AS SELECT * FROM saved_messages");
        assert_eq!(local.maildir_picker_current(&local_visit), Err(SOURCE_CHANGED));
    }

    #[test]
    fn switch_stages_a_fresh_account_and_rejects_replayed_visits_after_switching_back() {
        let a=Fixture::new();
        let b=Fixture::new();
        a.populate();
        b.populate();
        b.exec(c"UPDATE messages SET subject='Second account' WHERE id=10");
        let mut original=App::open(&a.path());
        original.select_message(10);
        let old_reader=original.reader_header_key().unwrap();
        let old_source=original.source_file.clone();
        let visit=original.account_switch_source().unwrap();
        let alias=a.path().with_extension("alias");
        fs::hard_link(a.path(),&alias).unwrap();
        assert!(original.open_another_account(&visit,&alias).unwrap().is_none());
        assert!(original.open_another_account(&visit,&b.path().with_extension("absent")).is_err());
        assert_eq!(original.reader_header_key(),Some(old_reader));
        assert!(original.body_text().contains("Fixture body."));

        let mut other=original.open_another_account(&visit,&b.path()).unwrap().unwrap();
        assert_eq!(other.messages[0].1,"Second account");
        assert_eq!(other.message_id,None);
        assert!(other.body_text().is_empty());
        assert!(other.startup_folder_revision()!=original.startup_folder_revision());
        assert!(!other.switch_source_current(&visit));
        let other_reader=other.begin_reader(10).unwrap();
        assert_ne!(other_reader,old_reader);
        assert!(!other.finish_reader(crate::reader_load::ReadResult { source:old_source,
            request:old_reader,scene:Err("retired".into()),forward: None, recipients: None, reply: None }));
        let other_visit=other.account_switch_source().unwrap();
        let returned=other.open_another_account(&other_visit,&a.path()).unwrap().unwrap();
        assert!(!returned.switch_source_current(&visit));
        assert!(returned.open_another_account(&visit,&b.path()).is_err());
        assert!(returned.switch_source_current(&returned.account_switch_source().unwrap()));
        assert_eq!(original.reader_header_key(),Some(old_reader));
    }

    #[cfg(target_os="linux")]
    #[test]
    fn same_inode_picker_witness_preserves_a_live_sqlite_read_lock() {
        use std::os::fd::AsRawFd;
        let a=Fixture::new();
        a.populate();
        let alias=a.path().with_extension("link");
        fs::hard_link(a.path(),&alias).unwrap();
        let app=App::open(&a.path());
        let visit=app.account_switch_source().unwrap();
        // Open the probe before acquiring a SQLite lock and retain it until
        // after the transaction. An OFD query can see this process's POSIX lock.
        let probe=File::open(a.path()).unwrap();
        let store=app.store.as_ref().unwrap();
        store.begin_feed_snapshot().unwrap();
        let mut pin=store.prepare(c"SELECT id FROM main.folders LIMIT 1",&[]).unwrap();
        assert!(pin.next().unwrap());
        let read_locked=|| {
            // SQLite's Unix VFS uses a 510-byte shared lock range following
            // PENDING_BYTE and RESERVED_BYTE.
            let mut lock:libc::flock=unsafe { std::mem::zeroed() };
            lock.l_type=libc::F_WRLCK as _;
            lock.l_whence=libc::SEEK_SET as _;
            lock.l_start=0x4000_0002;
            lock.l_len=510;
            assert_eq!(unsafe { libc::fcntl(probe.as_raw_fd(),libc::F_OFD_GETLK,&mut lock) },0);
            lock.l_type==libc::F_RDLCK as _
        };
        assert!(read_locked());
        for path in [&a.path(),&alias] {
            assert!(app.open_another_account(&visit,path).unwrap().is_none());
            assert!(read_locked());
        }
        drop(pin);
        store.end_feed_snapshot(true).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn switch_rejects_a_replaced_picker_source_and_withdraws_a_replaced_staged_target() {
        let a=Fixture::new(); let b=Fixture::new(); let replacement=Fixture::new();
        a.populate(); b.populate(); replacement.populate();
        let original=App::open(&a.path());
        let visit=original.account_switch_source().unwrap();
        let staged=original.open_another_account(&visit,&b.path()).unwrap().unwrap();
        let target=staged.account_switch_source().unwrap();
        fs::rename(replacement.path(),b.path()).unwrap();
        assert!(!staged.switch_source_current(&target));
        assert!(original.switch_source_current(&visit));
        fs::rename(b.path(),a.path()).unwrap();
        assert!(!original.switch_source_current(&visit));
        assert!(original.open_another_account(&visit,&a.path()).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn explicit_recovery_requires_a_stable_regular_replacement_without_ambiguous_sidecars() {
        let a = Fixture::new(); let b = Fixture::new(); let c = Fixture::new();
        a.populate(); b.populate(); c.populate();
        b.exec(c"UPDATE messages SET subject='Replacement' WHERE id=10");
        let path = a.path();
        let mut app = App::open(&path);
        app.select_message(10);
        let before = app.account_picker_origin().unwrap();
        let old_alias = path.with_extension("retained");
        fs::hard_link(&path, &old_alias).unwrap();
        fs::rename(b.path(), &path).unwrap();
        assert!(!app.picker_origin_current(&before));
        let fresh = app.account_picker_origin().unwrap();
        assert!(app.open_picked_account(&fresh, &old_alias).is_err());
        let alias = path.with_extension("other-name");
        fs::hard_link(&path, &alias).unwrap();
        assert!(app.open_picked_account(&fresh, &alias).is_err());
        fs::remove_file(alias).unwrap();

        for suffix in ["-wal", "-shm", "-journal"] {
            let mut name = path.as_os_str().to_owned(); name.push(suffix);
            std::os::unix::fs::symlink(path.with_extension("absent"), &name).unwrap();
            assert!(!app.picker_origin_current(&fresh));
            assert!(app.account_picker_origin().is_none());
            assert!(app.open_picked_account(&fresh, &path).is_err());
            fs::remove_file(name).unwrap();
        }
        let selected = app.open_picked_account(&fresh, &path).unwrap().unwrap();
        assert_eq!(selected.messages[0].1, "Replacement");
        assert_eq!(selected.message_id, None);
        assert_eq!(app.messages[0].1, "Fixture subject");
        assert_eq!(app.message_id, Some(10));
        fs::rename(c.path(), &path).unwrap();
        assert!(!app.picker_origin_current(&fresh));
        assert!(app.open_picked_account(&fresh, &old_alias).is_err());
        fs::remove_file(&path).unwrap();
        assert!(app.account_picker_origin().is_none());
    }

    #[test]
    fn opening_an_existing_account_is_an_explicit_new_readonly_presentation() {
        let startup = Fixture::new();
        let selected = Fixture::new();
        let missing = App::open(&startup.path());
        assert!(missing.profile_missing);
        selected.populate();
        let writer = sync::sqlite::Db::open(&selected.path()).unwrap();
        writer.exec(c"PRAGMA journal_mode=WAL; PRAGMA wal_autocheckpoint=0;
            INSERT INTO messages(id,folder_id,subject,date,empty,deleted) VALUES(41,1,'Committed in WAL',2100000000,0,0)").unwrap();
        let before = fs::read(selected.path()).unwrap();
        let app = missing.open_existing_account(&selected.path()).unwrap();
        assert_eq!(app.profile, selected.path());
        assert_eq!(app.folder_id, Some(1));
        assert_eq!(app.messages[0].1, "Committed in WAL");
        assert!(app.reader_header_key().is_none() && app.message_id.is_none() && app.body_text().is_empty());
        assert_ne!(app.reader_generation, missing.reader_generation);
        assert_eq!(app.foreground_refresh().unwrap(), ForegroundRefresh::LocalAccount);
        assert_eq!(fs::read(selected.path()).unwrap(), before);
        assert!(missing.profile_missing && !startup.path().exists());

        // A stale picker callback on the now-published account cannot replace it.
        assert!(app.open_existing_account(&selected.path()).is_err());
        // A file delivered to the original pathname is valid when explicitly chosen.
        startup.populate();
        startup.exec(c"DELETE FROM folders; DELETE FROM messages");
        let empty = missing.open_existing_account(&startup.path()).unwrap();
        assert_eq!(empty.profile, startup.path());
        assert!(empty.folder_id.is_none() && empty.messages.is_empty());
        assert_eq!(empty.status, crate::AppStatus::EmptyFolders);
        assert_eq!(empty.foreground_refresh().unwrap(), ForegroundRefresh::LocalAccount);
    }

    #[test]
    fn existing_account_choice_rejects_missing_incompatible_and_replaced_files() {
        let startup = Fixture::new();
        let f = Fixture::new();
        let missing = App::open(&startup.path());
        assert!(missing.open_existing_account(&f.path()).is_err());
        assert!(!f.path().exists());
        assert!(missing.open_existing_account(f.path().parent().unwrap()).is_err());
        fs::write(f.path(), b"ordinary bytes, not SQLite").unwrap();
        assert_eq!(missing.open_existing_account(&f.path()).err().as_deref(), Some(NOT_LOCAL_ACCOUNT));
        assert_eq!(fs::read(f.path()).unwrap(), b"ordinary bytes, not SQLite");
        fs::remove_file(f.path()).unwrap();
        f.exec(c"CREATE TABLE unrelated(id)");
        assert_eq!(missing.open_existing_account(&f.path()).err().as_deref(), Some(NOT_LOCAL_ACCOUNT));
        assert!(!startup.path().exists() && missing.profile_missing);

        let a = Fixture::new(); a.populate();
        let b = Fixture::new(); b.populate();
        b.exec(c"UPDATE messages SET subject='Collision' WHERE id=10");
        let held = Arc::new(File::open(a.path()).unwrap());
        fs::rename(a.path(), a.path().with_file_name("old.db")).unwrap();
        fs::rename(b.path(), a.path()).unwrap();
        // Replace between held-file acquisition and the actual read-only open.
        // Equal folder and message IDs are not evidence of file identity.
        assert!(App::stage_local_account(&a.path(), held, None,sync::SourceScope::Offline).is_err());
        assert!(missing.profile_missing && missing.source_file.is_none());
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn selected_account_and_its_file_body_keep_the_exact_linux_filename() {
        use std::{ffi::OsStr, os::unix::ffi::OsStrExt};
        let startup = Fixture::new();
        let selected = Fixture::new();
        selected.populate();
        selected.exec(c"UPDATE message_parts SET data_location=2,data=NULL WHERE id=20");
        let db = selected.path().with_file_name(OsStr::from_bytes(b"account-'\xFF\".db"));
        fs::rename(selected.path(), &db).unwrap();
        let parts = db.with_file_name(OsStr::from_bytes(b"account-'\xFF\".db_att"));
        fs::create_dir(&parts).unwrap();
        fs::write(parts.join("20"), b"Selected account file body.").unwrap();
        let before = fs::read(&db).unwrap();

        let mut app = App::open(&startup.path()).open_existing_account(&db).unwrap();
        assert_eq!(app.profile.as_os_str().as_bytes(), db.as_os_str().as_bytes());
        assert_eq!(app.messages[0].0, 10);
        app.select_message(10);
        assert_eq!(app.body_text(), "Selected account file body.");
        assert_eq!(fs::read(&db).unwrap(), before);
        assert_eq!(fs::read_dir(startup.path().parent().unwrap()).unwrap().count(), 0);
    }

    #[cfg(unix)]
    #[test]
    fn explicitly_selected_regular_account_symlink_uses_the_selected_file() {
        let startup = Fixture::new();
        let selected = Fixture::new();
        selected.populate();
        let link = selected.path().with_file_name("chosen");
        std::os::unix::fs::symlink(selected.path(), &link).unwrap();
        let app = App::open(&startup.path()).open_existing_account(&link).unwrap();
        assert_eq!(app.profile,link);
        assert_eq!(app.messages[0].1,"Fixture subject");
        assert_eq!(app.foreground_refresh().unwrap(), ForegroundRefresh::LocalAccount);
    }

    #[test]
    fn local_refresh_publishes_committed_rows_and_withdrawals_without_syncing() {
        let f = Fixture::new();
        f.populate();
        let mut app = App::open(&f.path());
        assert!(app.can_foreground_refresh());
        assert_eq!(app.foreground_refresh().unwrap(), ForegroundRefresh::LocalAccount);
        app.select_message(10);
        let old = app.reader_header_key().unwrap();
        let held = app.source_file.clone().unwrap();
        f.exec(c"INSERT INTO messages(id,folder_id,subject,date,empty,deleted)
            VALUES(42,1,'Locally delivered',2100000000,0,0)");
        let original_db = fs::read(f.path()).unwrap();
        assert_eq!(app.reload_local_account(true).unwrap(), FeedChange::SameFolder);
        assert_eq!(fs::read(f.path()).unwrap(), original_db);
        assert!(std::sync::Arc::ptr_eq(&held, app.source_file.as_ref().unwrap()));
        assert_eq!(app.messages.iter().map(|row| row.0).collect::<Vec<_>>(), [42,10]);
        assert_eq!(app.message_id, Some(10));
        assert_eq!(app.body_text(), "Fixture body.");
        assert_ne!(app.reader_header_key(), Some(old));

        f.exec(c"UPDATE messages SET deleted=1 WHERE id IN (10,42)");
        app.reload_local_account(true).unwrap();
        assert_eq!(app.folder_id,Some(1));
        assert!(app.message_id.is_none() && app.messages.is_empty());
        assert_eq!(app.status, crate::AppStatus::EmptyMessages);
        f.exec(c"UPDATE folders SET visible=0");
        app.reload_local_account(true).unwrap();
        assert!(app.folders.is_empty() && app.folder_id.is_none());
        assert_eq!(app.status, crate::AppStatus::EmptyFolders);
        assert!(app.can_foreground_refresh()); // A valid empty account can receive local mail.
    }

    #[test]
    fn only_the_selected_visible_empty_remote_folder_can_be_never_synced() {
        use crate::AppStatus::{EmptyFolders, EmptyMessages, FolderNotSynced};
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE folders ADD COLUMN local_only; ALTER TABLE folders ADD COLUMN last_updated;
            UPDATE folders SET name='Equal',local_only=NULL,last_updated=NULL;
            INSERT INTO folders(id,name,visible,local_only,last_updated) VALUES
            (3,'Equal',1,1,0),(4,'Equal',1,0,19),(5,'Equal',1,2,NULL),
            (6,'Equal',1,0,'0'),(7,'Equal',1,0.0,NULL),(8,'Equal',1,X'00',0),(9,'Equal',1,0,0)");
        let mut app = App::open(&f.path());
        assert_eq!(app.messages[0].0,10); // A visible message wins even if the remote folder was never checked.
        assert!(app.status.is_empty());
        for (id, expected) in [(2,FolderNotSynced),(3,EmptyMessages),(4,EmptyMessages),(5,EmptyMessages),
            (6,EmptyMessages),(7,EmptyMessages),(8,EmptyMessages),(9,FolderNotSynced)] {
            assert!(app.select_folder(id));
            assert_eq!(app.status, expected);
        }
        // An external check changes only the folder, not its stable ID/label or the empty feed.
        f.exec(c"UPDATE folders SET last_updated=100 WHERE id=2; UPDATE folders SET last_updated=NULL WHERE id=4");
        assert!(app.select_folder(2));
        assert_eq!(app.status,EmptyMessages);
        assert!(app.select_folder(4));
        assert_eq!(app.status,FolderNotSynced);
        f.exec(c"UPDATE folders SET local_only=1 WHERE id=4");
        app.reload_local_account(true).unwrap();
        assert_eq!(app.status,EmptyMessages);
        f.exec(c"UPDATE folders SET visible=0");
        app.reload_local_account(true).unwrap();
        assert_eq!(app.status,EmptyFolders);
    }

    #[test]
    fn no_local_dispatch_or_replacement_publication_for_missing_rejected_or_withdrawn_store() {
        let blank = Fixture::new();
        for create in [false, true] {
            if create { blank.exec(c"CREATE TABLE unrelated(id)"); }
            let mut app = App::open(&blank.path());
            assert!(!app.can_foreground_refresh());
            assert_eq!(app.foreground_refresh().unwrap(), ForegroundRefresh::Unavailable);
            assert!(app.reload_local_account(true).is_err());
        }

        let f = Fixture::new();
        let other = Fixture::new();
        f.populate(); other.populate();
        other.exec(c"UPDATE messages SET subject='Other identity'");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let selected = app.reader_header_key().unwrap();
        // An actual storage read failure cannot clear the retained publication either.
        let writer = sync::sqlite::Db::open(&f.path()).unwrap();
        writer.exec(c"BEGIN EXCLUSIVE").unwrap();
        assert!(app.reload_local_account(true).is_err());
        assert_eq!(app.reader_header_key(),Some(selected));
        assert_eq!(app.messages[0].1,"Fixture subject");
        writer.exec(c"ROLLBACK").unwrap();
        drop(writer);
        let saved = f.path().with_file_name("original");
        fs::rename(f.path(), &saved).unwrap();
        fs::rename(other.path(), f.path()).unwrap();
        assert!(app.foreground_refresh().is_err());
        assert!(app.reload_local_account(true).is_err());
        assert_eq!(app.messages[0].1,"Fixture subject");
        assert_eq!(app.reader_header_key(),Some(selected));
        fs::rename(f.path(), other.path()).unwrap();
        fs::rename(saved,f.path()).unwrap();
        f.exec(c"ALTER TABLE messages RENAME TO replaced_messages;
            CREATE VIEW messages AS SELECT * FROM replaced_messages");
        assert!(app.foreground_refresh().is_err());
        assert!(app.reload_local_account(true).is_err());
        assert_eq!(app.reader_header_key(),Some(selected));
        assert!(app.store.as_ref().unwrap().check_page_version().is_err()); // Old publication was not advanced.
        assert!(!App::open(&f.path()).can_foreground_refresh());
        f.exec(c"DROP VIEW messages; ALTER TABLE replaced_messages RENAME TO messages");
        assert!(app.reload_local_account(true).is_ok());
    }

    #[test]
    fn a_local_publication_never_prepares_a_newly_registered_v1_profile() {
        let f = Fixture::new();
        f.populate();
        let mut app = App::open(&f.path());
        // A version/owner change cannot turn a local click into a schema upgrade.
        f.exec(c"PRAGMA application_id=0x534d444d; PRAGMA user_version=1");
        let before = fs::read(f.path()).unwrap();
        assert!(app.foreground_refresh().is_err());
        assert!(app.reload_local_account(true).is_err());
        assert_eq!(fs::read(f.path()).unwrap(),before);
        assert_eq!(app.messages[0].1,"Fixture subject");
    }

    #[test]
    fn active_switch_round_trips_a_registered_maildir_without_scanning_or_upgrading_it() {
        let physical=Fixture::new();
        physical.populate();
        let mirror=Fixture::new();
        let source=mirror.path().with_file_name("Maildir");
        for part in ["cur","new","tmp"] { fs::create_dir_all(source.join(part)).unwrap(); }
        // Fixture setup only. The unread source entry makes accidental initial scanning observable.
        sync::configure_maildir(&mirror.path(),&source).unwrap();
        fs::write(source.join("new/unscanned"),b"Subject: unscanned\r\n\r\nbody").unwrap();
        let bytes=fs::read(mirror.path()).unwrap();
        let welcome=App::open(&physical.path().with_extension("missing"));
        let chosen=welcome.open_existing_account(&mirror.path()).unwrap();
        assert!(chosen.maildir_first_scan_pending() && chosen.messages.is_empty());
        assert!(!chosen.can_choose_initial_account() && !chosen.offers_feed_compose());
        assert!(chosen.switch_target_current(&chosen.account_switch_source().unwrap()));
        assert_eq!(chosen.profile, mirror.path());
        assert!(!welcome.profile.exists());
        assert_eq!(fs::read(mirror.path()).unwrap(),bytes);
        let account=App::open(&physical.path());
        let first=account.account_switch_source().unwrap();
        let mut staged=account.open_another_account(&first,&mirror.path()).unwrap().unwrap();
        let registration=staged.account_switch_source().unwrap();
        assert!(staged.switch_source_current(&registration));
        assert!(staged.maildir_first_scan_pending() && staged.messages.is_empty());
        assert!(!staged.offers_feed_compose());
        assert_eq!(staged.foreground_refresh().unwrap(),ForegroundRefresh::Registered);
        let back=staged.open_another_account(&registration,&physical.path()).unwrap().unwrap();
        assert_eq!(back.messages[0].1,"Fixture subject");
        assert_eq!(fs::read(mirror.path()).unwrap(),bytes);
        assert!(source.join("new/unscanned").is_file());
        assert!(!back.switch_source_current(&first));

        // An equivalent path spelling still changes the persisted registration.
        // Path component equality alone would accept this stale picker visit.
        #[cfg(unix)]
        mirror.exec(c"UPDATE mirror SET source=CAST(source || x'2f' AS BLOB)");
        #[cfg(windows)]
        mirror.exec(c"UPDATE mirror SET source=CAST(source || x'5c00' AS BLOB)");
        assert!(!staged.switch_source_current(&registration));
        assert!(staged.open_another_account(&registration,&physical.path()).is_err());
        assert!(staged.maildir_first_scan_pending());
        assert!(staged.foreground_refresh().is_err());
        assert_eq!(staged.reload_comparing_rows(true),FeedChange::OtherMailbox);
        assert!(staged.maildir_first_scan_pending());
        assert!(!staged.switch_source_current(&registration));
        let renewed=staged.account_switch_source().unwrap();
        assert!(staged.switch_source_current(&renewed));
        assert_eq!(staged.foreground_refresh().unwrap(),ForegroundRefresh::Registered);
        assert!(staged.open_another_account(&renewed,&physical.path()).unwrap().is_some());
    }

    #[test]
    fn active_picker_excludes_forged_maildir_and_reads_cached_rows_with_source_offline() {
        let physical=Fixture::new(); physical.populate();
        let account=App::open(&physical.path());
        let visit=account.account_switch_source().unwrap();
        let (mirror, _, _, _)=opened_maildir();
        fs::rename(mirror.path().with_file_name("Maildir"),mirror.path().with_file_name("disconnected")).unwrap();
        let staged=account.open_another_account(&visit,&mirror.path()).unwrap().unwrap();
        assert_eq!(staged.messages.len(),2);
        assert!(!staged.maildir_first_scan_pending());
        drop(staged);
        mirror.exec(c"DROP VIEW messages; CREATE VIEW messages AS SELECT 1 AS id");
        let before=fs::read(mirror.path()).unwrap();
        assert!(account.open_another_account(&visit,&mirror.path()).is_err());
        assert_eq!(fs::read(mirror.path()).unwrap(),before);
        assert!(account.switch_source_current(&visit));
    }

    #[test]
    fn active_picker_reads_only_the_registered_current_imap_cache_and_rechecks_its_epoch() {
        let physical=Fixture::new(); physical.populate();
        let mut original=App::open(&physical.path());
        original.select_message(10);
        let visit=original.account_switch_source().unwrap();
        let cache=Fixture::new();
        sync::configure_imap(&cache.path(),"example.invalid",993,"synthetic","INBOX").unwrap();
        let failed=Fixture::new();
        fs::write(failed.path(),b"original unreadable startup file").unwrap();
        let welcome=App::open(&failed.path());
        assert!(welcome.can_choose_initial_account() && !welcome.profile_missing);
        let initial=welcome.open_existing_account(&cache.path()).unwrap();
        let initial_token=initial.account_switch_source().unwrap();
        assert!(initial.messages.is_empty() && initial.switch_target_current(&initial_token));
        let empty=original.open_another_account(&visit,&cache.path()).unwrap().unwrap();
        let empty_token=empty.account_switch_source().unwrap();
        assert!(empty.messages.is_empty() && empty.switch_target_current(&empty_token));
        cache.exec(c"UPDATE remote SET active=1,epoch=2,through_uid=1;
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded)
            VALUES(10,1,1,0,'Cached',x'61',1,0,x'6361636865'),(11,2,1,0,'Staging',x'62',1,0,x'6e6577');
            INSERT INTO imap_dates(id,date_ms) VALUES(10,1000),(11,2000)");
        assert!(empty.switch_source_current(&empty_token) && !empty.switch_target_current(&empty_token));
        assert!(!initial.switch_target_current(&initial_token));
        let mut chosen=welcome.open_existing_account(&cache.path()).unwrap();
        assert_eq!(chosen.messages.iter().map(|r|r.0).collect::<Vec<_>>(),[10]);
        chosen.select_message(10);
        assert_eq!(chosen.body_text(),"cache");
        assert_eq!(fs::read(failed.path()).unwrap(),b"original unreadable startup file");
        let bytes=fs::read(cache.path()).unwrap();
        let mut staged=original.open_another_account(&visit,&cache.path()).unwrap().unwrap();
        let target=staged.account_switch_source().unwrap();
        assert!(staged.switch_target_current(&target));
        assert_eq!(staged.messages.iter().map(|r|(r.0,r.1.as_str())).collect::<Vec<_>>(),[(10,"Cached")]);
        assert!(staged.message_id.is_none());
        staged.select_message(10);
        assert_eq!(staged.body_text(),"cache");
        let back=staged.open_another_account(&target,&physical.path()).unwrap().unwrap();
        assert_eq!(back.messages[0].1,"Fixture subject");
        assert!(back.message_id.is_none() && !back.switch_source_current(&visit));
        assert_eq!(fs::read(cache.path()).unwrap(),bytes);
        cache.exec(c"UPDATE remote SET active=epoch");
        assert!(staged.switch_source_current(&target) && !staged.switch_target_current(&target));
        cache.exec(c"UPDATE remote SET instance=instance+1");
        assert!(!staged.switch_source_current(&target));
        cache.exec(c"PRAGMA user_version=4");
        assert!(welcome.open_existing_account(&cache.path()).is_err());
        assert!(original.open_another_account(&visit,&cache.path()).is_err());
        cache.exec(c"PRAGMA user_version=5; DROP VIEW message_parts; CREATE VIEW message_parts AS SELECT 1 AS id");
        assert!(original.open_another_account(&visit,&cache.path()).is_err());
        assert!(welcome.open_existing_account(&cache.path()).is_err());
        assert!(welcome.can_choose_initial_account() && welcome.source_file.is_none());
        assert_eq!(fs::read(failed.path()).unwrap(),b"original unreadable startup file");
        assert_eq!(original.body_text(),"Fixture body.");
        assert!(original.switch_source_current(&visit));
    }

    #[test]
    fn registration_keeps_its_source_not_just_its_kind_or_folder_id() {
        let (f, mut maildir, _, _) = opened_maildir();
        assert_eq!(maildir.foreground_refresh().unwrap(), ForegroundRefresh::Registered);
        assert!(maildir.reload_local_account(true).is_err());
        f.exec(c"DELETE FROM mirror");
        assert!(maildir.foreground_refresh().is_err());

        let f = Fixture::new();
        sync::configure_imap(&f.path(),"example.invalid",993,"one","Sent").unwrap();
        let mut imap = App::open(&f.path());
        assert_eq!(imap.foreground_refresh().unwrap(), ForegroundRefresh::Registered);
        assert!(imap.reload_local_account(true).is_err());
        f.exec(c"UPDATE remote SET mailbox='Other'");
        assert!(imap.foreground_refresh().is_err());
        imap.reload();
        assert_eq!(imap.foreground_refresh().unwrap(), ForegroundRefresh::Registered);
        f.exec(c"UPDATE remote SET instance=instance+1");
        assert!(imap.foreground_refresh().is_err());
    }

    fn opened_maildir() -> (Fixture, App, i64, i64) {
        let fixture = Fixture::new();
        let profile = fixture.path();
        let source = profile.with_file_name("Maildir");
        for dir in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(dir)).unwrap(); }
        for subject in ["Missing", "Complete"] {
            fs::write(source.join("new").join(subject),
                format!("Subject: {subject}\r\nContent-Type: text/plain\r\n\r\nFixture body.")).unwrap();
        }
        sync::configure_maildir(&profile, &source).unwrap();
        sync::run_pending(&profile).unwrap();
        fixture.exec(c"DELETE FROM maildir_bodies WHERE id IN
            (SELECT id FROM maildir_messages WHERE subject='Missing')");
        let app = App::open(&profile);
        let missing = app.messages.iter().find(|row| row.1 == "Missing").unwrap().0;
        let complete = app.messages.iter().find(|row| row.1 == "Complete").unwrap().0;
        (fixture, app, missing, complete)
    }

    #[test]
    fn manual_refresh_binds_only_the_open_missing_body_on_its_published_revision() {
        let (fixture, mut app, missing, complete) = opened_maildir();
        assert!(app.manual_refresh_target().is_none()); // Populated list, no open reader.
        app.select_message(complete);
        assert!(app.manual_refresh_target().is_none());
        app.select_message(missing);
        assert!(app.manual_refresh_target().is_some());
        fixture.exec(c"UPDATE maildir_messages SET subject='Changed' WHERE subject='Complete'");
        assert!(app.manual_refresh_target().is_none()); // Same selected row, stale feed.
        app.reload();
        assert_eq!(app.message_id, Some(missing));
        assert!(app.manual_refresh_target().is_some());
        app.dismiss_reader();
        assert!(app.manual_refresh_target().is_none());
    }

    #[test]
    fn manual_refresh_does_not_substitute_the_current_profile_for_the_held_file() {
        let (fixture, mut app, missing, _) = opened_maildir();
        app.select_message(missing);
        let original = std::sync::Arc::downgrade(app.source_file.as_ref().unwrap());
        let target = app.manual_refresh_target().unwrap();
        let other = fixture.path().with_file_name("other.db");
        fs::copy(fixture.path(), &other).unwrap();
        app.source_file = Some(fs::File::open(other).unwrap().into());
        assert!(app.manual_refresh_target().is_none());
        app.source_file = None;
        assert!(app.manual_refresh_target().is_none());
        // The dispatched capture keeps the very same File alive after the App releases it.
        assert!(original.upgrade().is_some());
        drop(target);
        assert!(original.upgrade().is_none());
    }
}
