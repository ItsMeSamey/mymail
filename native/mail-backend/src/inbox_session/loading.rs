//! Inbox refresh, remote search and footer transitions. The host executes effects
//! and reports completion using the operation ID returned when they were issued.

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct LoadingInputs {
    pub rows_loaded: bool,
    pub manual_search: bool,
    pub single_folder: bool,
    pub push_capable: bool,
    pub check_mail_supported: bool,
    pub has_accounts: bool,
    pub has_remote_folders: bool,
    pub folder_loading: bool,
    pub folder_has_more: bool,
}

/// A limit of zero requests the whole remainder. The platform keeps the
/// original mailbox/epoch proof with each subrange; only counts cross JNI.
pub fn page_size(total: usize, limit: usize) -> usize {
    if limit == 0 { total } else { limit.min(total) }
}

pub fn progress(completed: i32, total: i32, maximum: i32) -> i32 {
    if total <= 0 || maximum <= 0 { return 0; }
    (i64::from(completed.clamp(0, total)) * i64::from(maximum) / i64::from(total)) as i32
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LocalRows {
    Pending,
    Other,
    EmptyUnsynced,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LocalRecovery {
    Wait,
    Acknowledge,
    Requery,
}

/// Only a newer settled mailbox operation and rows committed by the active
/// query can authorize a local reread. Pending/failed queries do not consume it.
pub fn recover_local(consumed: u64, settled: u64, rows: LocalRows) -> LocalRecovery {
    if settled <= consumed {
        return LocalRecovery::Wait;
    }
    match rows {
        LocalRows::Pending => LocalRecovery::Wait,
        LocalRows::Other => LocalRecovery::Acknowledge,
        LocalRows::EmptyUnsynced => LocalRecovery::Requery,
    }
}

#[cfg(test)]
#[test]
fn local_recovery_does_not_treat_retained_or_failed_rows_as_a_commit() {
    use LocalRecovery::{Acknowledge, Requery, Wait};
    use LocalRows::{EmptyUnsynced, Other, Pending};
    assert_eq!(recover_local(0, 0, EmptyUnsynced), Wait);
    assert_eq!(recover_local(0, 7, Pending), Wait);
    assert_eq!(recover_local(0, 7, EmptyUnsynced), Requery);
    assert_eq!(recover_local(7, 7, EmptyUnsynced), Wait);
    assert_eq!(recover_local(7, 6, EmptyUnsynced), Wait);
    assert_eq!(recover_local(7, 8, Other), Acknowledge);
    assert_eq!(recover_local(8, 8, EmptyUnsynced), Wait);
}

impl LoadingInputs {
    pub fn folder_footer(self, pending: bool) -> Footer {
        if !self.rows_loaded || self.manual_search || !self.single_folder || !self.has_accounts {
            Footer::Hidden
        } else if self.folder_loading || pending {
            Footer::FolderLoading
        } else if self.folder_has_more {
            Footer::LoadFolderPage
        } else {
            Footer::Hidden
        }
    }

    pub fn can_search(self, performed: bool) -> bool {
        self.manual_search && self.single_folder && self.has_accounts && self.push_capable && !performed
    }

    pub fn refresh(self, performed: bool) -> Option<RefreshAction> {
        if !self.rows_loaded { return None; }
        if self.can_search(performed) {
            Some(RefreshAction::RemoteSearch)
        } else if !self.manual_search && self.has_accounts && self.check_mail_supported && self.has_remote_folders {
            Some(RefreshAction::Synchronize)
        } else {
            None
        }
    }
}

#[cfg(test)]
#[test]
fn progress_is_atomic_and_bounded_for_large_mailboxes() {
    assert_eq!(progress(i32::MAX / 2 + 1, i32::MAX, 10_000), 5_000);
    assert_eq!(progress(-1, 1, 10_000), 0);
    assert_eq!(progress(1, 0, 10_000), 0);
    assert_eq!(progress(23, 22, 10_000), 10_000);
    assert_eq!(page_size(150, 0), 150);
    assert_eq!(page_size(150, 25), 25);
    assert_eq!(page_size(5, 25), 5);
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Footer {
    Hidden,
    FolderLoading,
    LoadFolderPage,
    SendingRemoteQuery,
    DownloadingRemoteResults { downloading: usize, total: usize },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RefreshAction {
    Synchronize,
    RemoteSearch,
}

#[derive(Debug, Eq, PartialEq)]
pub enum LoadingEffect {
    Synchronize,
    LoadFolderPage,
    SearchRemote,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LoadingError {
    NoNetwork,
    SynchronizationFailed,
    RemoteSearchFailed,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct OperationId(u64);

#[derive(Debug)]
enum Pending {
    Sync,
    FolderPage,
    Search(Footer),
}

#[derive(Debug, Default)]
pub struct LoadingState {
    last_id: u64,
    pending: Option<(OperationId, Pending)>,
    remote_performed: bool,
    pull_spinner: bool,
}

impl LoadingState {
    /// Retire the old view/query, invalidating callbacks while preserving ID uniqueness.
    /// Return the outstanding operation so the host can cancel it where supported.
    pub fn reset(&mut self, restored_remote_performed: bool) -> Option<OperationId> {
        self.remote_performed = restored_remote_performed;
        self.pull_spinner = false;
        self.pending.take().map(|(id, _)| id)
    }

    pub fn remote_performed(&self) -> bool {
        self.remote_performed
    }

    pub fn progress(&self) -> bool {
        self.pending.is_some()
    }

    pub fn pull_spinner(&self) -> bool {
        self.pull_spinner
    }

    pub fn remote_search_pending(&self) -> bool {
        matches!(self.pending, Some((_, Pending::Search(_))))
    }

    pub fn footer(&self, input: LoadingInputs) -> Footer {
        if let Some((_, Pending::Search(footer))) = self.pending {
            return footer;
        }
        input.folder_footer(matches!(self.pending, Some((_, Pending::FolderPage))))
    }

    pub fn refresh_action(&self, input: LoadingInputs) -> Option<RefreshAction> {
        if self.pending.is_some() { None } else { input.refresh(self.remote_performed) }
    }

    pub fn pull(&mut self, input: LoadingInputs) -> Option<(OperationId, LoadingEffect)> {
        match self.refresh_action(input)? {
            RefreshAction::RemoteSearch => self.start_search(true),
            RefreshAction::Synchronize => {
                let id = self.begin(Pending::Sync)?;
                self.pull_spinner = true;
                Some((id, LoadingEffect::Synchronize))
            }
        }
    }

    /// The legacy explicit menu action checks connectivity; pull delegates to the
    /// controller, which can report failure asynchronously.
    pub fn search_from_menu(
        &mut self,
        input: LoadingInputs,
        connected: bool,
    ) -> Result<Option<(OperationId, LoadingEffect)>, LoadingError> {
        if !self.can_search_remote(input) || self.pending.is_some() {
            return Ok(None);
        }
        if !connected {
            return Err(LoadingError::NoNetwork);
        }
        Ok(self.start_search(false))
    }

    pub fn activate_footer(
        &mut self,
        input: LoadingInputs,
    ) -> Option<(OperationId, LoadingEffect)> {
        if self.pending.is_some() {
            return None;
        }
        match self.footer(input) {
            Footer::LoadFolderPage => Some((
                self.begin(Pending::FolderPage)?,
                LoadingEffect::LoadFolderPage,
            )),
            _ => None,
        }
    }

    pub fn remote_query_complete(&mut self, id: OperationId, total: usize, limit: usize) {
        if let Some((current, Pending::Search(footer))) = &mut self.pending {
            if *current == id {
                *footer = Footer::DownloadingRemoteResults {
                    downloading: page_size(total, limit),
                    total,
                };
            }
        }
    }

    pub fn finish_search(&mut self, id: OperationId, success: bool) -> Option<LoadingError> {
        if !matches!(self.pending, Some((current, Pending::Search(_))) if current == id) {
            return None;
        }
        self.pending = None;
        self.pull_spinner = false;
        (!success).then_some(LoadingError::RemoteSearchFailed)
    }

    pub fn finish(&mut self, id: OperationId, success: bool) -> Option<LoadingError> {
        match self.pending {
            Some((current, Pending::Sync)) if current == id => {
                self.pending = None;
                self.pull_spinner = false;
                return (!success).then_some(LoadingError::SynchronizationFailed);
            }
            Some((current, Pending::FolderPage)) if current == id => {}
            _ => return None,
        }
        self.pending = None;
        None
    }

    /// Whether the explicit remote-search action is applicable. Connectivity is
    /// checked on activation, so it does not change menu visibility.
    pub fn can_search_remote(&self, input: LoadingInputs) -> bool {
        input.can_search(self.remote_performed)
    }

    fn start_search(&mut self, pull: bool) -> Option<(OperationId, LoadingEffect)> {
        let id = self.begin(Pending::Search(Footer::SendingRemoteQuery))?;
        self.remote_performed = true;
        self.pull_spinner = pull;
        Some((id, LoadingEffect::SearchRemote))
    }

    fn begin(&mut self, pending: Pending) -> Option<OperationId> {
        let id = OperationId(self.last_id.checked_add(1)?);
        self.last_id = id.0;
        self.pending = Some((id, pending));
        Some(id)
    }
}
