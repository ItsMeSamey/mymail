use std::{ffi::OsString, path::{Path, PathBuf}};
use mail_reader_document::ReaderDocument;
mod body_decode;
mod flowed;
mod imap_name;
mod reader;
mod reader_load;
mod reader_navigation;
mod reader_link_copy;
mod reader_image_slots;
mod reader_headers;
#[cfg(feature = "legacy-ui")]
mod row_status_icon;
mod reply;
mod reply_attribution;
mod quote_date;
mod reader_envelope;
mod catalog;
#[cfg(target_os = "linux")]
#[cfg(feature = "legacy-ui")]
mod folder_counts;
mod calendar;
mod data_home;
mod draft;
mod profile_path;
mod startup_folder;
#[cfg(any(target_os = "linux", target_os = "windows", test))]
#[cfg(feature = "legacy-ui")]
mod pane_drag;
mod store;
#[cfg(feature = "legacy-ui")]
mod storage;
mod sync;
#[cfg(target_os = "linux")]
#[path = "platform/linux/mod.rs"]
#[cfg(feature = "legacy-ui")]
mod linux_platform;
#[cfg(target_os = "linux")]
#[cfg(feature = "legacy-ui")]
mod linux;
#[cfg(target_os = "windows")]
#[cfg(feature = "legacy-ui")]
mod windows;
#[cfg(all(windows, not(feature = "legacy-ui")))]
#[path = "windows/quote_date.rs"]
mod windows_icu;
#[cfg(all(windows, feature = "legacy-ui"))]
use windows::quote_date as windows_icu;
#[cfg(test)]
mod tests;
#[cfg(test)]
mod app_state_tests;
#[cfg(test)]
mod forward_tests;

#[cfg(test)]
mod maildir_reply_tests;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum FolderChoiceState { Hidden, CurrentOnly, Alternatives }

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum AppStatus { Notice(String), EmptyFolders, EmptyMessages, FolderNotSynced }

impl AppStatus {
    pub(crate) fn text(&self, ids: &[&str]) -> &str {
        self.localized(&catalog::EmptyLabels::from_ids(ids))
    }

    pub(crate) fn localized(&self, names: &catalog::EmptyLabels) -> &str {
        match self {
            Self::Notice(text) => text,
            Self::EmptyFolders => names.folders,
            Self::EmptyMessages => names.messages,
            Self::FolderNotSynced => names.not_synced,
        }
    }
    pub(crate) fn is_empty(&self) -> bool { matches!(self, Self::Notice(text) if text.is_empty()) }
    fn clear(&mut self) { *self = Self::Notice(String::new()); }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum ForegroundRefresh { Unavailable, LocalAccount, Registered }

pub(crate) struct App {
    refresh_source: Option<sync::RefreshSource>,
    pub profile: PathBuf,
    profile_missing: bool,
    // A later loss of an established mailbox must never reopen the startup chooser.
    awaiting_initial_account: bool,
    first_scan_source: Option<PathBuf>,
    store: Option<store::Store>,
    // A selected refresh can outlive this App. Share its original handle, not a duplicated fd.
    source_file: Option<std::sync::Arc<std::fs::File>>,
    reply: Option<reply::Offer>,
    forward: reply::ForwardState,
    longer_heading: Option<String>, // selected visit only; never copied into feed rows
    compact_recipients: Option<(reader_load::ReadRequest, reader_envelope::CompactRecipients)>,
    pub folders: Vec<store::FolderRow>,
    folder_counts_loaded: bool,
    pub messages: Vec<store::MessageRow>,
    pub folder_id: Option<i64>,
    pub message_id: Option<i64>,
    pub reader: ReaderDocument,
    page: store::PageRequest,
    inbox_sort: store::InboxSort,
    arrival_sort_available: bool,
    subject_sort_available: bool,
    sender_context: Option<store::SenderContext>,
    sender_folder: Option<i64>,
    attachment_sort_available: bool,
    rejected_order_folders: [Option<i64>; 4],
    // Retained only for a previously selected order that the current folder
    // cannot represent. A refused preference write never creates this intent.
    deferred_inbox_sort: Option<store::InboxSort>,
    flag_sort_fields: u8,
    flag_page_generation: u64,
    reader_identity: store::PhysicalReaderIdentity,
    startup: startup_folder::StartupState,
    reader_generation: u64,
    verify_page_on_delivery: bool,
    retained_prior_body: bool,
    // Same-message reloads can retain old text while a newer request is pending.
    // Zero while awaiting a body; a second delivery for the same visit is a new publication.
    body_publication: u64,
    older: Option<store::MessageCursor>,
    newer: Option<store::MessageCursor>,
    folder_limit: bool,
    pub(crate) status: AppStatus,
    reader_owns_status: bool,
}

/// Native row IDs belong to one mailbox and folder. A replacement file can reuse all of them.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum FeedChange { Unchanged, SameFolder, SameFolderNewChoices, OtherFolder, OtherMailbox }

impl FeedChange {
    fn keeps_folder(self) -> bool { matches!(self, Self::Unchanged | Self::SameFolder | Self::SameFolderNewChoices) }

    // Valid for an already mounted chooser during a data reload, never for initial mount or relabeling.
    fn keeps_folder_rows(self) -> bool { matches!(self, Self::Unchanged | Self::SameFolder) }

    #[cfg(any(windows, test))]
    fn position(self, rows: &[store::MessageRow], id: Option<i64>) -> Option<usize> {
        let id = id?;
        if !self.keeps_folder() { return None; }
        rows.iter().position(|row| row.0 == id)
    }
}

impl App {
    pub fn open(path: &Path) -> Self {
        let mut app = Self::open_selected(path, None, store::Store::open).0;
        app.awaiting_initial_account = app.store.is_none();
        app
    }

    /// Read decorations only for an expanded chooser, against its published folder snapshot.
    pub(crate) fn prepare_folder_counts(&mut self) {
        if self.refresh_source.as_ref() != Some(&sync::RefreshSource::LocalAccount) { return; }
        let (Some(store), Some(file)) = (&self.store, &self.source_file) else { return };
        let version = self.startup.version;
        // A path-only match on an older VFS suffices for ordinary browsing, but
        // cannot attest that these optional counts still describe the same file.
        let still_current = || store.check_worker_source(file, &self.profile).is_ok() && store.data_version() == Ok(version);
        if still_current() {
            if self.folder_counts_loaded { return; }
            if store.read_folder_counts(&mut self.folders, version).is_ok() && still_current() {
                self.folder_counts_loaded = true;
                return;
            }
        }
        // Never keep an old description on a changed or displaced source.
        for row in &mut self.folders { row.unread_count = None; row.starred_count = None; }
        self.folder_counts_loaded = false;
    }

    pub(crate) fn can_choose_initial_account(&self) -> bool { self.awaiting_initial_account }

    /// Reopen after import without moving the reader when its selection survived.
    pub fn reload(&mut self) {
        self.reload_comparing_rows(false);
    }

    /// A retaining view can compare both publications before the old one is dropped.
    fn reload_comparing_rows(&mut self, compare_rows: bool) -> FeedChange {
        let (updated, same_source) = Self::open_selected(&self.profile, Some(self), store::Store::open);
        self.install_reload(updated, same_source, compare_rows)
    }

    fn install_reload(&mut self, mut updated: Self, same_source: bool, compare_rows: bool) -> FeedChange {
        updated.flag_page_generation = self.flag_page_generation;
        updated.awaiting_initial_account = self.awaiting_initial_account && updated.store.is_none();
        updated.startup.generation = self.startup.generation.wrapping_add(1);
        updated.reader_generation = self.reader_generation.wrapping_add(1);
        let same_folder = self.folder_id == updated.folder_id && self.folder_id.is_some_and(|id| updated.retains_folder(self, id));
        if same_source && same_folder {
            if let Some((id, row)) = self.message_id.and_then(|id| updated.messages.iter().find(|row| row.0 == id && updated.retains_reader()).map(|row| (id,row))) {
                updated.message_id = Some(id);
                updated.longer_heading = updated.resolve_reader_heading(id);
                updated.verify_page_on_delivery |= self.verify_page_on_delivery;
                let same_header = self.messages.iter().find(|old| old.0 == id).is_some_and(|old|
                    old.1 == row.1 && self.longer_heading == updated.longer_heading
                        && old.2.sender == row.2.sender && old.2.address == row.2.address
                        && old.2.timestamp_ms == row.2.timestamp_ms);
                if same_header && !self.reader.text.is_empty() {
                    updated.reader = std::mem::take(&mut self.reader);
                    updated.retained_prior_body = true;
                }
            }
        }
        let change = if !same_source {
            FeedChange::OtherMailbox
        } else if !same_folder {
            FeedChange::OtherFolder
        } else if !compare_rows || self.folders.len() != updated.folders.len()
            || !self.folders.iter().zip(&updated.folders).all(|(old, new)| old.same_choice(new)) {
            FeedChange::SameFolderNewChoices
        } else if self.message_id == updated.message_id && !updated.messages.is_empty() && self.messages == updated.messages {
            FeedChange::Unchanged
        } else {
            FeedChange::SameFolder
        };
        *self = updated;
        change
    }

    pub(crate) fn maildir_first_scan_pending(&self) -> bool { self.first_scan_source.is_some() }

    pub(crate) fn first_scan_target(&self) -> Option<sync::FirstMaildirScan> {
        Some(sync::FirstMaildirScan { source: self.first_scan_source.clone()?, file: self.source_file.clone()? })
    }

    pub fn body_text(&self) -> &str { &self.reader.text }

    fn empty(path: &Path) -> Self {
        Self {
            startup: Default::default(), inbox_sort: Default::default(), arrival_sort_available: false, subject_sort_available: false, sender_context: None, sender_folder: None, attachment_sort_available: false, rejected_order_folders: [None; 4], deferred_inbox_sort: None, flag_sort_fields: 0, flag_page_generation: 0, reader_identity: Default::default(), refresh_source: None,
            profile: path.to_owned(), profile_missing: false, awaiting_initial_account: false, first_scan_source: None,
            body_publication: 0,
            source_file: None, reply: None, forward: reply::ForwardState::Unavailable, longer_heading: None, compact_recipients: None,
            store: None, folders: vec![], folder_counts_loaded: false, messages: vec![], folder_id: None, message_id: None,
            reader: ReaderDocument::default(), reader_generation: 0, verify_page_on_delivery: false, retained_prior_body: false, page: store::PageRequest::Newest, older: None, newer: None, folder_limit: false, status: AppStatus::Notice(String::new()), reader_owns_status: false,
        }
    }

    fn open_selected(path: &Path, previous: Option<&Self>,
        open_store: impl FnOnce(&Path) -> Result<store::Store, String>,
    ) -> (Self, bool) {
        let mut app = Self::empty(path);
        // A dangling final symlink still occupies the startup path; the existing
        // profile preparation code rejects it, rather than offering setup there.
        if let Err(error) = path.symlink_metadata() {
            app.profile_missing = error.kind() == std::io::ErrorKind::NotFound;
            app.status = AppStatus::Notice(if app.profile_missing {
                "No account database found."
            } else {
                "Unable to access the account database."
            }.into());
            return (app, false);
        }
        if let Err(error) = sync::prepare_profile(path) { app.status = AppStatus::Notice(error); return (app, false); }
        let Ok(source_file) = store::open_file_witness(path) else {
            app.status = AppStatus::Notice("Unable to access the account database.".into());
            return (app, false);
        };
        let held = std::sync::Arc::new(source_file);
        let previous = previous.filter(|old| old.source_file.as_deref()
            .is_some_and(|f| draft::same_open_file(f, held.as_ref()).unwrap_or(false)));
        let same_source = match open_store(path).and_then(|store| app.read_mailbox(store, previous, &held, sync::SourceScope::All)) {
            Ok(same_source) => same_source,
            // The store and folders may already be staged while reading the first page.
            Err(error) => return (Self { status: AppStatus::Notice(error), ..Self::empty(path) }, false),
        };
        if let Some(store) = &app.store {
            if let Err(error) = store.check_source(&held, path) {
                return (Self { status: AppStatus::Notice(error), ..Self::empty(path) }, false);
            }
            app.source_file = Some(held);
        }
        (app, same_source)
    }

    /// Stage the folder list, feed and source admission on one read snapshot.
    fn read_mailbox(&mut self, store: store::Store, previous: Option<&Self>,
        held: &std::fs::File, scope: sync::SourceScope) -> Result<bool, String> {
        if scope == sync::SourceScope::All { store.begin_feed_snapshot()?; }
        let origin = if scope == sync::SourceScope::All { store.foreground_source(scope).ok().flatten() } else { store.foreground_source(scope)? };
        if scope != sync::SourceScope::All && origin.is_none() {
            return Err(if previous.is_some() { store::SOURCE_CHANGED } else { store::NOT_LOCAL_ACCOUNT }.into());
        }
        // A registered mirror can change its mailbox in place, retaining identical folder IDs.
        if let Some(old) = previous { self.sender_context = old.sender_context; }
        store.6.set(self.sender_context);
        let previous = previous.filter(|old| old.refresh_source == origin);
        self.arrival_sort_available = origin == Some(sync::RefreshSource::LocalAccount) && store.has_arrival_column()?;
        if origin == Some(sync::RefreshSource::LocalAccount) {
            self.flag_sort_fields = store.flag_sort_fields()?;
            self.subject_sort_available = store.has_subject_key()?;
            if self.subject_sort_available { self.sender_folder = store.sender_folder()?; }
            self.attachment_sort_available = store.has_attachment_key()?;
        }
        if let Some(old) = previous {
            let requested = old.deferred_inbox_sort.unwrap_or(old.inbox_sort);
            if requested.field() == store::SortField::Sender && origin == Some(sync::RefreshSource::LocalAccount) {
                // The choice belongs to this physical account, not the last
                // folder ID. Use Date until load_page admits the actual Inbox.
                self.inbox_sort = requested.for_source(false);
                self.deferred_inbox_sort = Some(requested);
            } else {
                self.inbox_sort = old.inbox_sort.for_source(self.sort_field_available(old.inbox_sort.field()));
                self.deferred_inbox_sort = old.deferred_inbox_sort.filter(|sort| self.sort_field_available(sort.field()));
            }
            if let (Some(prior), Some(id), Some(folder)) = (&old.store, old.message_id, old.folder_id) {
                use store::PhysicalReaderIdentity::{Legacy, Unverified, Verified};
                let needs_legacy_key = prior.has_flag_visits() || matches!(old.reader_identity, Verified(_));
                let now = Self::selected_reader_identity(&store, origin.as_ref(), folder, id, false, needs_legacy_key);
                let keep = match (&old.reader_identity, &now) {
                    (Legacy, Legacy) => !prior.has_flag_visits(),
                    (Verified(old), Verified(new)) => old == new,
                    (Legacy, Verified(new)) => prior.matches_flag_visit(folder, id, new),
                    _ => false,
                };
                self.reader_identity = if keep { now } else { Unverified };
                if keep && prior.has_flag_visits() && self.flag_sort_fields != 0 {
                    store.inherit_flag_visits(prior)?;
                }
            }
        }
        let version = store.data_version()?;
        let (folders, limited, supports_startup) = store.startup_folder_list(origin.as_ref())?;
        self.startup.available = supports_startup && origin == Some(sync::RefreshSource::LocalAccount);
        self.folder_limit = limited;
        self.folders = folders;
        self.startup.version = version;
        if let Some(old) = previous { self.inherit_startup_folder(old); }
        self.store = Some(store);
        let page = self.read_selected_page(previous);
        let store = self.store.as_ref().unwrap();
        let end = store.end_feed_snapshot(page.is_ok());
        page.and(end)?;
        if scope != sync::SourceScope::All {
            if store.data_version()? != version { return Err("The mailbox changed during refresh. Try again.".into()); }
            store.check_foreground_file(held, &self.profile)?;
        }
        self.refresh_source = origin;
        Ok(previous.is_some())
    }

    fn selected_reader_identity(store: &store::Store, origin: Option<&sync::RefreshSource>,
        folder: i64, id: i64, current_page: bool, needs_legacy_key: bool) -> store::PhysicalReaderIdentity {
        use store::PhysicalReaderIdentity::{Legacy, Unverified};
        if origin != Some(&sync::RefreshSource::LocalAccount) { return Legacy; }
        store.physical_reader_identity(folder, id, current_page, needs_legacy_key).unwrap_or(Unverified)
    }

    fn retains_reader(&self) -> bool {
        self.reader_identity != store::PhysicalReaderIdentity::Unverified
    }

    fn read_selected_page(&mut self, previous: Option<&Self>) -> Result<(), String> {
        let retained = previous.and_then(|old| match old.folder_id {
            Some(id) => self.retains_folder(old, id).then_some(id),
            // The first usable publication may arrive after an empty launch.
            // At that point a reauthenticated startup choice still precedes Inbox.
            None => self.startup_folder_id(),
        });
        let first = retained.and_then(|id| self.folders.iter().find(|row| row.id == id))
            .or_else(|| self.folders.first());
        let Some(id) = first.map(|row| row.id) else {
            self.store.as_ref().unwrap().check_empty_feed_schema()?;
            self.status = AppStatus::EmptyFolders;
            return Ok(());
        };
        self.folder_id = Some(id);
        let same_folder = previous.filter(|old| old.folder_id == Some(id) && self.retains_folder(old, id));
        // A cursor from a removed Arrival column cannot seek in the Date ordering.
        let request = same_folder.filter(|old| self.deferred_inbox_sort.is_none() && old.inbox_sort == self.inbox_sort && !matches!(self.inbox_sort.field(),store::SortField::Subject | store::SortField::Attachment | store::SortField::Unread | store::SortField::Starred | store::SortField::Sender)
            && old.message_id.map_or_else(|| old.store.as_ref().is_none_or(|s| !s.has_flag_visits()), |_| self.retains_reader()))
            .map_or(store::PageRequest::Newest, |old| old.page);
        if !self.load_page(id, request) {
            return Err(self.status.text(&[]).to_owned());
        }
        if !self.messages.is_empty() {
            // Subject cursors resolve their full text in the original snapshot.
            // On refresh re-anchor a deep page by a surviving published row.
            let anchor = same_folder.and_then(|old| old.message_id.filter(|_| self.retains_reader())
                .or_else(|| (old.message_id.is_none() && old.inbox_sort == self.inbox_sort
                    && matches!(self.inbox_sort.field(),store::SortField::Subject | store::SortField::Attachment | store::SortField::Unread | store::SortField::Starred | store::SortField::Sender) && !matches!(old.page,store::PageRequest::Newest))
                    .then(|| old.messages.first().map(|r| r.0)).flatten()));
            if let Some(open) = anchor.filter(|&open| !self.messages.iter().any(|row| row.0 == open)) {
                if let Some((request, page)) = self.store.as_ref().unwrap().page_at_message(id, open, self.inbox_sort)? {
                    self.install_page(id, request, page);
                    self.verify_page_on_delivery = true;
                }
            }
        }
        Ok(())
    }

    /// Compose belongs to an admitted feed, including an empty account. A
    /// registered but unscanned empty Maildir still presents Retry instead.
    pub(crate) fn offers_feed_compose(&self) -> bool {
        self.store.is_some() && !(self.maildir_first_scan_pending() && self.messages.is_empty())
    }

    pub(crate) fn folder_choice_state(&self) -> FolderChoiceState {
        match self.folders.as_slice() {
            [] => FolderChoiceState::Hidden,
            [only] if self.folder_id == Some(only.id) => FolderChoiceState::CurrentOnly,
            _ => FolderChoiceState::Alternatives,
        }
    }

    pub fn select_folder(&mut self, id: i64) -> bool {
        if !self.folders.iter().any(|row| row.id == id) { return false; }
        self.startup.resolved = true;
        if self.message_id.is_some() && matches!(self.inbox_sort.field(), store::SortField::Unread | store::SortField::Starred) {
            self.dismiss_reader();
        }
        self.load_page(id, store::PageRequest::Newest)
    }
    pub(crate) fn inbox_sort(&self) -> store::InboxSort { self.inbox_sort }
    pub(crate) fn flag_page_generation(&self) -> u64 { self.flag_page_generation }
    fn folder_order_slot(field: store::SortField) -> Option<usize> {
        match field {
            store::SortField::Attachment => Some(0), store::SortField::Unread => Some(1), store::SortField::Starred => Some(2), store::SortField::Sender => Some(3),
            _ => None,
        }
    }

    fn rejected_order(&self, field: store::SortField) -> bool {
        self.folder_id.is_some() && Self::folder_order_slot(field).is_some_and(|slot| self.rejected_order_folders[slot] == self.folder_id)
    }

    pub(crate) fn sort_field_available(&self, field: store::SortField) -> bool {
        if self.rejected_order(field) { return false; }
        match field {
            store::SortField::Date => true,
            store::SortField::Arrival => self.arrival_sort_available,
            store::SortField::Subject => self.subject_sort_available,
            store::SortField::Sender => self.sender_context.is_some() && self.sender_folder.is_some() && self.sender_folder==self.folder_id,
            store::SortField::Attachment => self.attachment_sort_available,
            store::SortField::Unread => self.flag_sort_fields & 8 != 0,
            store::SortField::Starred => self.flag_sort_fields & 16 != 0,
        }
    }

    pub(crate) fn arrival_sort_available(&self) -> bool { self.arrival_sort_available }
    pub(crate) fn date_order(&self) -> store::DateOrder { self.inbox_sort.order() }

    pub(crate) fn set_date_order(&mut self, order: store::DateOrder) -> Result<(), String> {
        self.set_inbox_sort(self.inbox_sort.with_order(order))
    }

    pub(crate) fn set_date_order_with(&mut self, order: store::DateOrder, highlight: Option<i64>,
        persist: impl FnOnce() -> Result<(), String>) -> Result<(), String> {
        self.set_inbox_sort_with(self.inbox_sort.with_order(order), highlight, persist)
    }

    pub(crate) fn set_inbox_sort(&mut self, sort: store::InboxSort) -> Result<(), String> {
        if sort.field()==store::SortField::Sender && self.refresh_source==Some(sync::RefreshSource::LocalAccount)
            && !self.sort_field_available(sort.field()) {
            self.set_inbox_sort_with(sort.for_source(false),None,||Ok(()))?;
            self.deferred_inbox_sort=Some(sort);
            return Ok(());
        }
        if self.rejected_order(sort.field()) {
            self.deferred_inbox_sort=Some(sort);
            return Ok(());
        }
        let effective=sort.for_source(self.sort_field_available(sort.field()));
        match self.set_inbox_sort_with(effective,None,|| Ok(())) {
            Err(error) if matches!(error.as_str(), store::INVALID_ATTACHMENT_ORDER | store::INVALID_FLAG_ORDER | store::INVALID_SENDER_ORDER) => {
                self.set_inbox_sort_with(sort.for_source(false),None,|| Ok(()))?;
                self.deferred_inbox_sort=Some(sort);
                self.set_notice(error);
                Ok(())
            }
            result => result,
        }
    }

    /// A sort republishes the page and re-admits its reader. Only an independent
    /// foreground notice survives; a reader error and an empty state belong to
    /// the visit/page that produced them.
    fn sort_foreground_notice(&self) -> Option<String> {
        match &self.status {
            AppStatus::Notice(text) if !self.reader_owns_status && !text.is_empty() => Some(text.clone()),
            _ => None,
        }
    }

    /// Visible Date may be a substitute for an unavailable saved criterion.
    /// Explicitly accepting it is then a real edit, even if the rows look identical.
    pub(crate) fn sort_is_committed(&self, sort: store::InboxSort) -> bool {
        self.inbox_sort == sort && self.deferred_inbox_sort.is_none()
    }

    pub(crate) fn commit_inbox_sort(
        &mut self, sort: store::InboxSort, highlight: Option<i64>, offered: Option<&str>,
        save: impl FnOnce(&str, store::InboxSort) -> Result<(), String>,
    ) -> Result<bool, String> {
        let key = self.inbox_order_pref_key()?;
        if offered.is_some_and(|bound| bound != key.as_str()) { return Err(store::SOURCE_CHANGED.into()); }
        if self.sort_is_committed(sort) { return Ok(false); }
        self.set_inbox_sort_with(sort, highlight, || save(&key, sort))?;
        Ok(true)
    }

    pub(crate) fn set_inbox_sort_with(&mut self, sort: store::InboxSort, highlight: Option<i64>,
        persist: impl FnOnce() -> Result<(), String>) -> Result<(), String> {
        if self.sort_is_committed(sort) { return Ok(()); }
        if !self.sort_field_available(sort.field()) {
            return Err("This order is unavailable for this account.".into());
        }
        let staged = if let Some(store) = &self.store {
            let file = self.source_file.as_deref().ok_or(store::SOURCE_CHANGED)?;
            store.check_source(file, &self.profile)?;
            if self.folder_id.is_none() && store.data_version()? != self.startup.version {
                return Err("The mailbox changed. Refresh the message list.".into());
            }
            let anchor = self.message_id.or_else(|| highlight.filter(|id| self.messages.iter().any(|r| r.0 == *id)));
            let page = match self.folder_id.map(|folder| store.reordered_page(folder, anchor, sort)).transpose() {
                Err(error) if matches!(error.as_str(), store::INVALID_ATTACHMENT_ORDER | store::INVALID_FLAG_ORDER | store::INVALID_SENDER_ORDER) => {
                    if let Some(slot) = Self::folder_order_slot(sort.field()) { self.rejected_order_folders[slot] = self.folder_id; }
                    return Err(error);
                }
                result => result?,
            };
            store.check_source(file, &self.profile)?;
            page
        } else { return Err("Open an account before changing its date order.".into()); };
        persist()?;
        self.inbox_sort = sort;
        self.deferred_inbox_sort=None;
        if let (Some(folder), Some((request, page))) = (self.folder_id, staged) {
            self.install_sorted_page(folder, request, page);
        }
        Ok(())
    }

    fn install_sorted_page(&mut self, folder: i64, request: store::PageRequest, page: store::MessagePage) {
        let selected = self.message_id.take();
        self.install_page(folder, request, page);
        if let Some(id) = selected {
            self.message_id = Some(id);
            self.restore_reader(self.next_reader_request(folder, id), true);
            self.retained_prior_body = !self.reader.text.is_empty();
        }
    }

    pub(crate) fn set_sender_context_with(&mut self, context: store::SenderContext, highlight: Option<i64>,
        persist: impl FnOnce()->Result<(),String>) -> Result<bool,String> {
        let active = self.inbox_sort.field()==store::SortField::Sender && self.sender_context!=Some(context);
        if !active {
            persist()?;
            self.sender_context=Some(context);
            if let Some(store)=&self.store { store.6.set(Some(context)); }
            return Ok(false);
        }
        let store=self.store.as_ref().ok_or(store::SOURCE_CHANGED)?;
        let held=self.source_file.as_deref().ok_or(store::SOURCE_CHANGED)?;
        let folder=self.folder_id.ok_or(store::SOURCE_CHANGED)?;
        let anchor=self.message_id.or_else(||highlight.filter(|id|self.messages.iter().any(|row|row.0==*id)));
        let previous=store.6.replace(Some(context));
        let staged=(|| {
            store.check_source(held,&self.profile)?;
            let page=store.reordered_page(folder,anchor,self.inbox_sort)?;
            store.check_source(held,&self.profile)?;
            persist()?;
            Ok(page)
        })();
        let (request,page)=match staged { Ok(page)=>page, Err(error)=>{store.6.set(previous);return Err(error);} };
        self.sender_context=Some(context);
        self.install_sorted_page(folder,request,page);
        Ok(true)
    }

    fn display_page_request(&self, advance: bool) -> Option<store::PageRequest> {
        if advance { self.older.map(store::PageRequest::Older) }
        else { self.newer.map(store::PageRequest::Newer) }
    }

    pub(crate) fn has_display_page(&self, advance: bool) -> bool { self.display_page_request(advance).is_some() }

    pub(crate) fn turn_display_page(&mut self, advance: bool) -> bool {
        let (Some(folder), Some(request), Some(store), Some(file)) =
            (self.folder_id, self.display_page_request(advance), &self.store, &self.source_file) else { return false };
        // A reader dismissal can move a row between groups. Keep its original
        // visits until the replacement page and source have both been proved.
        let previous = store.take_flag_visits();
        let staged: Result<_, String> = (|| {
            store.check_source(file,&self.profile)?;
            store.check_page_version()?;
            let request = if previous.affects(self.inbox_sort.field()) {
                let anchor = self.message_id.or_else(|| self.messages.first().map(|row| row.0));
                let (_,page) = store.reordered_page(folder,anchor,self.inbox_sort)?;
                let adjacent = if advance { page.older.map(store::PageRequest::Older) }
                    else { page.newer.map(store::PageRequest::Newer) };
                let Some(next) = adjacent else { return Ok(None) };
                next
            } else { request };
            let adjacent = store.adjacent_page(folder,request,self.inbox_sort)?;
            store.check_page_version()?;
            store.check_source(file,&self.profile)?;
            Ok(adjacent.map(|page| (request,page)))
        })();
        match staged {
            Ok(Some((request,page))) => {
                self.startup.resolved = true;
                self.install_page(folder,request,page);
                true
            }
            refused => {
                store.restore_flag_visits(previous);
                if let Err(error) = refused { self.set_notice(error); }
                false
            }
        }
    }

    fn advancing_chronologically(&self, older: bool) -> bool {
        older == (self.inbox_sort.order() == store::DateOrder::LatestFirst)
    }
    pub fn has_older(&self) -> bool { self.has_display_page(self.advancing_chronologically(true)) }
    pub fn has_newer(&self) -> bool { self.has_display_page(self.advancing_chronologically(false)) }
    pub fn turn_page(&mut self, older: bool) { self.turn_display_page(self.advancing_chronologically(older)); }

    fn load_page(&mut self, folder: i64, request: store::PageRequest) -> bool {
        let Some(store) = self.store.as_ref() else { return false };
        let changing_folder = self.folder_id != Some(folder);
        let mut chosen = request;
        let desired=self.deferred_inbox_sort.unwrap_or(self.inbox_sort);
        let mut effective=desired.for_source(desired.field()!=store::SortField::Sender ||
            (self.sender_context.is_some() && self.sender_folder==Some(folder)));
        let mut refused=None;
        let page = store.ordered_page(folder, request, effective).or_else(|error| {
            if !matches!(error.as_str(), store::INVALID_ATTACHMENT_ORDER | store::INVALID_FLAG_ORDER | store::INVALID_SENDER_ORDER) { return Err(error); }
            chosen=store::PageRequest::Newest;
            effective=effective.for_source(false);
            refused=Some(error);
            store.ordered_page(folder,chosen,effective)
        }).and_then(|page| {
            if !matches!(request, store::PageRequest::Newest) && page.rows.is_empty() {
                chosen = store::PageRequest::Newest;
                store.ordered_page(folder, chosen, effective)
            } else { Ok(page) }
        }).and_then(|page| {
            if let Some(file) = self.source_file.as_deref() { store.check_source(file, &self.profile)?; }
            Ok(page)
        });
        self.reader_owns_status = false;
        match page {
            Ok(page) => {
                self.inbox_sort=effective;
                self.install_page(folder, chosen, page);
                self.deferred_inbox_sort=(effective!=desired).then_some(desired);
                if let Some(slot) = Self::folder_order_slot(desired.field()) {
                    if let Some(error) = refused {
                        self.rejected_order_folders[slot]=Some(folder);
                        self.set_notice(error);
                    } else if effective==desired && self.rejected_order_folders[slot]==Some(folder) {
                        self.rejected_order_folders[slot]=None;
                    }
                }
                true
            }
            Err(error) => {
                if changing_folder {
                    if self.message_id.is_some() { self.dismiss_reader(); }
                    self.folder_id = Some(folder);
                    self.messages.clear();
                    self.first_scan_source = None;
                    self.page = store::PageRequest::Newest;
                    self.older = None;
                    self.newer = None;
                }
                self.status = AppStatus::Notice(error);
                false
            }
        }
    }

    fn install_page(&mut self, folder: i64, request: store::PageRequest, page: store::MessagePage) {
        if self.message_id.is_some() { self.dismiss_reader(); }
        self.folder_id = Some(folder);
        self.page = request;
        self.older = page.older;
        self.newer = page.newer;
        self.first_scan_source = page.first_scan_source;
        self.status = if page.rows.is_empty() {
            if page.never_synced || self.maildir_first_scan_pending() {
                AppStatus::FolderNotSynced
            } else {
                AppStatus::EmptyMessages
            }
        } else if self.folder_limit {
            AppStatus::Notice("Showing the first 2,048 folders.".into())
        } else {
            AppStatus::Notice(String::new())
        };
        self.messages = page.rows;
    }

    pub(crate) fn begin_reader(&mut self, id: i64) -> Option<reader_load::ReadRequest> {
        let folder = self.folder_id?;
        if !self.messages.iter().any(|row| row.0 == id) { return None; }
        let request = self.next_reader_request(folder, id);
        self.activate_reader(request, self.message_id == Some(id) && self.verify_page_on_delivery);
        Some(request)
    }
    fn next_reader_request(&self, folder: i64, id: i64) -> reader_load::ReadRequest {
        reader_load::ReadRequest { generation: self.reader_generation.wrapping_add(1), folder, id }
    }
    fn activate_reader(&mut self, request: reader_load::ReadRequest, verify_page: bool) {
        use store::PhysicalReaderIdentity::{Legacy, Unverified};
        let identity = self.store.as_ref().map(|s| Self::selected_reader_identity(s,
            self.refresh_source.as_ref(), request.folder, request.id, true, s.has_flag_visits())).unwrap_or(Unverified);
        if self.message_id == Some(request.id) && (identity == Unverified || identity != self.reader_identity) {
            self.reader = ReaderDocument::default();
            self.retained_prior_body = false;
        }
        self.restore_reader(request, verify_page || identity != Legacy);
        self.reader_identity = identity;
        if matches!(self.inbox_sort.field(), store::SortField::Unread | store::SortField::Starred)
            && self.reader_page_current() {
            let change = self.store.as_ref().unwrap().remember_flag_visit(request.folder, request.id, self.inbox_sort.field());
            match change {
                Ok(Some(previous)) => { self.republish_flag_page(request.id, previous); }
                Ok(None) => (),
                Err(error) => self.set_notice(error),
            }
        }
    }
    /// Rebind the page and both cursors after releasing an effective override.
    fn republish_flag_page(&mut self, anchor: i64, previous: store::PriorFlagVisits) -> bool {
        let Some(store) = &self.store else { return false };
        let (Some(folder),Some(file)) = (self.folder_id,&self.source_file) else {
            store.restore_flag_visits(previous);
            self.set_notice(store::SOURCE_CHANGED.into());
            return false;
        };
        let staged = store.check_source(file, &self.profile)
            .and_then(|()| store.reordered_page(folder, Some(anchor), self.inbox_sort))
            .and_then(|p| { store.check_source(file, &self.profile)?; Ok(p) });
        let (request,page) = match staged {
            Ok(p) => p,
            Err(error) => { store.restore_flag_visits(previous); self.set_notice(error); return false; }
        };
        let changed = page.rows != self.messages || self.older != page.older || self.newer != page.newer;
        self.page = request;
        self.older = page.older;
        self.newer = page.newer;
        self.messages = page.rows;
        if changed { self.flag_page_generation = self.flag_page_generation.wrapping_add(1); }
        changed
    }

    fn restore_reader(&mut self, request: reader_load::ReadRequest, verify_page: bool) {
        self.startup.resolved = true;
        self.reader_generation = request.generation;
        self.longer_heading = self.resolve_reader_heading(request.id);
        self.verify_page_on_delivery = verify_page;
        self.forward = self.store.as_ref().map_or(reply::ForwardState::Unavailable, |s|
            reply::ForwardState::Pending(s.published_page_version()));
        self.reply = None;
        self.compact_recipients = None;
        self.body_publication = 0;
        if self.message_id != Some(request.id) { self.reader = ReaderDocument::default(); self.retained_prior_body = false; }
        self.status.clear();
        self.reader_owns_status = false;
        self.message_id = Some(request.id);
    }

    fn set_notice(&mut self, notice: String) {
        self.status = AppStatus::Notice(notice);
        self.reader_owns_status = false;
    }

    fn reader_timestamp_ms(&self) -> Option<i64> {
        let key = self.reader_header_key()?;
        self.messages.iter().find(|row| row.0 == key.id)?.2.timestamp_ms
    }

    pub(crate) fn reader_header_key(&self) -> Option<reader_load::ReadRequest> {
        if self.retained_prior_body { return None; }
        Some(reader_load::ReadRequest {
            generation: self.reader_generation, folder: self.folder_id?, id: self.message_id?,
        })
    }

    // SQLite data_version is connection-local:
    // compare the UI Store only with its own published feed, never the worker's revision.
    #[cfg(any(windows, target_os = "linux"))]
    pub(crate) fn accepts_inline_cids(&self, key: reader_load::ReadRequest) -> bool {
        self.body_publication != 0 && !self.reader.inline_cids.is_empty() && self.reader_header_key() == Some(key)
            && self.source_file.as_deref().is_some_and(|f| draft::still_at(f, &self.profile).unwrap_or(false))
            && self.store.as_ref().is_some_and(|s| s.check_page_version().is_ok())
    }

    fn check_reader_source(&self, worker: Option<&std::fs::File>) -> Result<(), &'static str> {
        let (published, worker) = self.source_file.as_deref().zip(worker).ok_or(store::ACCOUNT_FILE_CHANGED)?;
        match draft::same_reader_source(published, worker) {
            Ok(true) => Ok(()),
            Ok(false) => Err(store::ACCOUNT_FILE_CHANGED),
            Err(_) => Err(store::ACCOUNT_FILE_UNVERIFIED),
        }
    }

    #[cfg(any(windows, target_os = "linux"))]
    #[cfg(feature = "legacy-ui")]
    pub(crate) fn accepts_inline_batch(&self, batch: &reader_load::CidResult) -> bool {
        self.accepts_inline_cids(batch.request) && self.check_reader_source(Some(&batch.source)).is_ok()
    }

    /// Read participants only when the user opens details for this selected publication.
    pub(crate) fn reader_details(&self, key: reader_load::ReadRequest) -> Result<reader_envelope::Envelope, String> {
        if self.reader_header_key() != Some(key) { return Err("The selected message changed.".into()); }
        let store = self.store.as_ref().ok_or("No mail store is open.")?;
        let source = self.source_file.as_deref().ok_or("No mail store is open.")?;
        store.check_source(source, &self.profile)?;
        let envelope = store.reader_envelope(key.folder, key.id)?;
        store.check_source(source, &self.profile)?;
        Ok(envelope)
    }

    pub(crate) fn compact_reader_recipients(&self) -> Option<&reader_envelope::CompactRecipients> {
        let (key, recipients) = self.compact_recipients.as_ref()?;
        (self.reader_header_key() == Some(*key)).then_some(recipients)
    }

    pub(crate) fn finish_reader(&mut self, mut result: reader_load::ReadResult) -> bool {
        let req = result.request;
        if self.reader_generation != req.generation || self.folder_id != Some(req.folder) || self.message_id != Some(req.id) { return false; }
        if self.verify_page_on_delivery && result.scene.is_ok()
            && !self.store.as_ref().is_some_and(|store| store.check_page_version().is_ok()) {
            result.scene = Err("The mailbox changed. Refresh the message list.".into());
        }
        // A successful read can wait in the native event queue across a profile replacement.
        if result.scene.is_ok() {
            if let Err(reason) = self.check_reader_source(result.source.as_deref()) { result.scene = Err(reason.into()); }
            else if !self.source_file.as_deref().is_some_and(|file| draft::reader_source_still_at(file, &self.profile).unwrap_or(false)) {
                result.scene = Err(store::ACCOUNT_FILE_CHANGED.into());
            }
        }
        self.retained_prior_body = false;
        self.forward = match (&self.forward, result.forward, &self.store) {
            (reply::ForwardState::Pending(version), Some(source), Some(store)) if result.scene.is_ok()
                && *version == store.published_page_version() && store.check_page_version().is_ok() =>
                reply::ForwardState::Ready(req, *version, source),
            _ => reply::ForwardState::Unavailable,
        };
        self.compact_recipients = result.recipients.filter(|_| result.scene.is_ok() &&
            (self.verify_page_on_delivery || self.store.as_ref().is_some_and(|s| s.check_page_version().is_ok())))
            .map(|recipients| (req, recipients));
        self.reply = if result.scene.is_ok() { result.reply } else { None };
        self.body_publication = self.body_publication.wrapping_add(1).max(1);
        match result.scene {
            Ok(body) => {
                self.reader = body;
                // A foreground operation may have posted a notice after admission.
                if std::mem::take(&mut self.reader_owns_status) { self.status.clear(); }
            }
            Err(error) => {
                self.reader = ReaderDocument::default();
                self.status = AppStatus::Notice(error);
                self.reader_owns_status = true;
            }
        }
        true
    }

    #[cfg(any(test, feature = "qt"))]
    fn select_message(&mut self, id: i64) {
        let Some(request) = self.begin_reader(id) else { return };
        if let Some(store) = &self.store {
            let (scene, metadata) = match store.read_body_with_metadata(request.folder, id, || Ok(()), reader::project) {
                Ok((doc, metadata)) => (Ok(doc), metadata),
                Err(error) => (Err(error), Default::default()),
            };
            let reply = store.direct_reply(request.folder, request.id, true).ok().flatten()
                .map(|pair| reply::Offer::new(request, pair));
            self.finish_reader(reader_load::ReadResult { request, source: self.source_file.clone(), scene, reply, recipients: metadata.recipients, forward: metadata.forward });
        }
    }
}

fn app_data_dir() -> Result<PathBuf, &'static str> {
    Ok(data_home::locate()?.join("app.smallthings.email"))
}

fn default_profile() -> Result<PathBuf, String> {
    Ok(app_data_dir().map_err(|_| "Cannot locate the application data directory. Use --profile PATH.")?
        .join("mail.db"))
}

#[derive(Debug, PartialEq)]
enum Action { Window, Compose(draft::DraftFields), Background, ConfigureMaildir(PathBuf), ConfigureImap { host: String, port: u16, account: String, mailbox: String }, Sync, Help, Version }

fn path_arg(args: &mut impl Iterator<Item = OsString>, name: &str) -> Result<PathBuf, String> {
    args.next().filter(|p| !p.is_empty() && !p.as_encoded_bytes().starts_with(b"--")).map(PathBuf::from)
        .ok_or_else(|| format!("{name} requires a path"))
}

fn text_arg(args: &mut impl Iterator<Item = OsString>, name: &str) -> Result<String, String> {
    args.next().and_then(|s| s.into_string().ok()).filter(|s| !s.is_empty() && !s.starts_with("--"))
        .ok_or_else(|| format!("--imap requires {name}"))
}

fn arguments(mut args: impl Iterator<Item = OsString>) -> Result<(Option<PathBuf>, Action), String> {
    let mut profile = None;
    let mut action = None;
    while let Some(arg) = args.next() {
        if arg == "--profile" {
            if profile.is_some() { return Err("Specify one account database.".into()); }
            profile = Some(path_arg(&mut args, "--profile")?);
        } else {
            let selected = match arg.to_str() {
                Some("--background") => Action::Background,
                Some("--sync") => Action::Sync,
                Some("--maildir") => Action::ConfigureMaildir(path_arg(&mut args, "--maildir")?),
                Some("--imap") => {
                    let host = text_arg(&mut args, "a host")?;
                    let port = text_arg(&mut args, "a port")?.parse::<u16>().ok().filter(|p| *p != 0)
                        .ok_or("Use a port from 1 to 65535.")?;
                    Action::ConfigureImap { host, port, account: text_arg(&mut args, "an account label")?,
                        mailbox: text_arg(&mut args, "a mailbox")? }
                },
                Some("--compose") => Action::Compose(draft::DraftFields::default()),
                Some(link) if link.get(..7).is_some_and(|s| s.eq_ignore_ascii_case("mailto:")) =>
                    Action::Compose(draft::mailto::parse(link)?),
                Some("--help" | "-h") => Action::Help,
                Some("--version") => Action::Version,
                _ => return Err("Unknown option. Use email --help.".into()),
            };
            if action.replace(selected).is_some() { return Err("Choose one launch action.".into()); }
        }
    }
    Ok((profile, action.unwrap_or(Action::Window)))
}

#[cfg(target_os = "linux")]
#[cfg(feature = "legacy-ui")]
use linux as host;
#[cfg(target_os = "windows")]
#[cfg(feature = "legacy-ui")]
use windows as host;

/// Run the native Mail application or execute a Mail command.
///
/// Pass arguments after the executable name. Hosts supporting background sync
/// must dispatch these same arguments when the OS invokes their executable
/// with `--background --profile PATH`.
///
/// On Windows, the host executable must link Mail's application resources
/// (`windows-resources/email.rc`), as the Win32 host loads them from its module.
#[cfg(feature = "legacy-ui")]
pub fn launch(args: impl IntoIterator<Item = OsString>) -> Result<(), String> {
    let (profile, action) = arguments(args.into_iter())?;
    match action {
        Action::Help => {
            println!("Usage: email [--profile PATH] [--compose | mailto:URI | --background | --sync | --maildir DIRECTORY | --imap HOST PORT LABEL MAILBOX | --version | --help]");
            return Ok(());
        }
        Action::Version => { println!("Email {}", env!("CARGO_PKG_VERSION")); return Ok(()); }
        _ => {}
    }
    let profile = match profile { Some(path) => path, None => default_profile()? };
    let profile = std::path::absolute(profile).map_err(|_| "Unable to resolve the account database path.")?;
    // Populate the static label before a reader or sync worker can need it.
    if matches!(action, Action::Window | Action::Compose(_) | Action::Background | Action::Sync) {
        catalog::reader_image_label();
    }
    match action {
        Action::Window => host::run(App::open(&profile), None),
        Action::Compose(fields) => host::run(App::open(&profile), Some(draft::DraftSession::unsaved(fields))),
        Action::Background => {
            #[cfg(target_os = "linux")]
            { linux_platform::background(&profile) }
            #[cfg(target_os = "windows")]
            { windows::background(&profile) }
        }
        Action::ConfigureMaildir(source) => {
            sync::configure_maildir(&profile, &source)?;
            #[cfg(target_os = "windows")]
            windows::wake(&profile)?;
            Ok(())
        }
        Action::ConfigureImap { host, port, account, mailbox } => {
            sync::configure_imap(&profile, &host, port, &account, &mailbox)?;
            #[cfg(target_os = "windows")]
            windows::wake(&profile)?;
            Ok(())
        }
        Action::Sync => {
            #[cfg(target_os = "linux")]
            let dispatched = linux_platform::worker::request_sync(&profile).map_err(|e| e.to_string())?;
            #[cfg(target_os = "windows")]
            let dispatched = None;
            let outcome = match dispatched { Some(outcome) => outcome, None => sync::run_pending(&profile)? };
            match outcome {
                sync::Outcome::NotConfigured => Err("Choose a Maildir or configure a desktop IMAP source first.".into()),
                sync::Outcome::Synced { added, updated, removed } => {
                    println!("Added {added}, updated {updated}, removed {removed}."); Ok(())
                }
                sync::Outcome::MoreAvailable { added, updated, removed } => {
                    println!("Added {added}, updated {updated}, removed {removed}. More mail is available; run --sync to continue."); Ok(())
                }
            }
        },
        Action::Help | Action::Version => unreachable!(),
    }
}

#[cfg(test)]
mod cli_tests {
    use super::*;
    fn parse(args: &[&str]) -> Result<(Option<PathBuf>, Action), String> {
        arguments(args.iter().map(OsString::from))
    }
    #[test]
    fn compose_is_an_explicit_window_action_not_a_configuration_or_sync_request() {
        assert_eq!(parse(&["--compose"]).unwrap(), (None, Action::Compose(draft::DraftFields::default())));
        let link = "mailto:inbox+tag@example.invalid?subject=test%20message&bcc=other@example.invalid";
        let expected = (Some(PathBuf::from("Draft A.db")), Action::Compose(draft::DraftFields {
            to: "inbox+tag@example.invalid".into(), subject: "test message".into(),
            bcc: "other@example.invalid".into(), ..draft::DraftFields::default()
        }));
        assert_eq!(parse(&["--profile", "Draft A.db", link]).unwrap(), expected);
        assert_eq!(parse(&[link, "--profile", "Draft A.db"]).unwrap(), expected);
        for args in [&[link, "--sync"][..], &["--compose", link], &[link, link], &["file:///tmp/mail"],
            &["mailto:a?subject=one%0Atwo"]] {
            assert!(parse(args).is_err());
        }
    }

    #[test]
    fn threaded_link_launches_the_existing_editor_without_turning_the_id_into_visible_text() {
        let (_, Action::Compose(fields)) = arguments(
            ["mailto:a@example.invalid?subject=Review&in-reply-to=%3Ca%40b%3E%3Cz%40t%3E".into()].into_iter()
        ).unwrap() else { panic!("expected a compose launch") };
        let mut session = draft::DraftSession::unsaved(fields);
        session.set(draft::Field::Body,"notes".into());
        assert_eq!(session.fields().subject, "Review");
        assert_eq!(session.fields().in_reply_to.as_ref().unwrap().message_id(), "<a@b>");
        assert!(session.key().is_none());
    }

    #[test]
    fn compose_link_focus_uses_the_recipient_that_was_actually_added() {
        use draft::Field::{Body, Subject, To};
        for (link, expected) in [
            ("mailto:", To), ("mailto:?subject=Review&cc=copy@example.invalid", To),
            ("mailto:?bcc=hidden@example.invalid&body=text", To),
            ("mailto:?to=team%2Btag@example.invalid", Subject),
            ("mailto:team%3Ftag%252B@example.invalid?subject=Review", Body),
        ] {
            let (_, Action::Compose(fields)) = parse(&[link]).unwrap() else { panic!("not a draft") };
            assert_eq!(draft::DraftSession::unsaved(fields).focus(), expected);
        }
    }

    #[test]
    fn keep_service_profile_in_both_orders() {
        let expected = (Some(PathBuf::from("A B.db")), Action::Background);
        assert_eq!(parse(&["--profile", "A B.db", "--background"]).unwrap(), expected);
        assert_eq!(parse(&["--background", "--profile", "A B.db"]).unwrap(), expected);
    }
    #[test]
    fn invalid_arguments_never_start_the_app() {
        for args in [&["--profile"][..], &["--profile", "--background"], &["--sync", "--sync"],
                     &["--background", "--sync"], &["--maildir"], &["--unknown"],
                     &["--profile", "one", "--profile", "two"]] {
            assert!(parse(args).is_err(), "{args:?}");
        }
        assert!(parse(&["--imap","example.invalid","0","Work","INBOX"]).is_err());
        assert!(parse(&["--imap","example.invalid","993","Work"]).is_err());
        assert_eq!(parse(&["--imap","example.invalid","993","Work","INBOX"]).unwrap(),
            (None, Action::ConfigureImap {host:"example.invalid".into(), port:993, account:"Work".into(), mailbox:"INBOX".into()}));
        assert_eq!(parse(&[]).unwrap(), (None, Action::Window));
        assert_eq!(parse(&["--maildir", "./fixture"]).unwrap(), (None, Action::ConfigureMaildir("./fixture".into())));
    }
}

#[cfg(feature = "qt")]
pub mod qt;
