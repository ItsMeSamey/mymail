//! Inbox refresh, remote search and footer transitions. The host executes effects
//! and reports completion using the operation ID returned when they were issued.

use alloc::{collections::VecDeque, string::String, vec::Vec};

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

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Footer {
    Hidden,
    FolderLoading,
    LoadFolderPage,
    SendingRemoteQuery,
    DownloadingRemoteResults { downloading: usize, total: usize },
    LoadRemotePage { limit: usize },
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
    LoadRemotePage(Vec<String>),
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
    RemotePage(usize),
}

#[derive(Debug, Default)]
pub struct LoadingState {
    last_id: u64,
    pending: Option<(OperationId, Pending)>,
    remote_performed: bool,
    pull_spinner: bool,
    extra_results: VecDeque<String>,
    remote_page_limit: usize,
}

impl LoadingState {
    /// Retire the old view/query, invalidating callbacks while preserving ID uniqueness.
    /// Return the outstanding operation so the host can cancel it where supported.
    pub fn reset(&mut self, restored_remote_performed: bool) -> Option<OperationId> {
        self.remote_performed = restored_remote_performed;
        self.pull_spinner = false;
        self.extra_results.clear();
        self.remote_page_limit = 0;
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
        if self.remote_performed && !self.extra_results.is_empty() {
            let in_flight = match self.pending {
                Some((_, Pending::RemotePage(count))) => count,
                _ => 0,
            };
            if self.extra_results.len() > in_flight {
                return Footer::LoadRemotePage { limit: self.remote_page_limit };
            }
        }
        if !input.rows_loaded || input.manual_search || !input.single_folder || !input.has_accounts {
            Footer::Hidden
        } else if input.folder_loading || matches!(self.pending, Some((_, Pending::FolderPage))) {
            Footer::FolderLoading
        } else if input.folder_has_more {
            Footer::LoadFolderPage
        } else {
            Footer::Hidden
        }
    }

    pub fn refresh_action(&self, input: LoadingInputs) -> Option<RefreshAction> {
        if !input.rows_loaded || self.pending.is_some() {
            return None;
        }
        if self.can_search_remote(input) {
            Some(RefreshAction::RemoteSearch)
        } else if !input.manual_search
            && input.has_accounts
            && input.check_mail_supported
            && input.has_remote_folders
        {
            Some(RefreshAction::Synchronize)
        } else {
            None
        }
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
            Footer::LoadRemotePage { limit } if input.single_folder && input.has_accounts => {
                let count = if limit == 0 {
                    self.extra_results.len()
                } else {
                    limit.min(self.extra_results.len())
                };
                let id = self.begin(Pending::RemotePage(count))?;
                let page = self.extra_results.iter().take(count).cloned().collect();
                Some((id, LoadingEffect::LoadRemotePage(page)))
            }
            _ => None,
        }
    }

    pub fn remote_query_complete(&mut self, id: OperationId, total: usize, limit: usize) {
        if let Some((current, Pending::Search(footer))) = &mut self.pending {
            if *current == id {
                *footer = Footer::DownloadingRemoteResults {
                    downloading: if limit == 0 { total } else { limit.min(total) },
                    total,
                };
            }
        }
    }

    /// Complete the initial remote query. Extra IDs are ordered by the controller.
    pub fn finish_search(
        &mut self,
        id: OperationId,
        limit: usize,
        extra: Vec<String>,
        success: bool,
    ) -> Option<LoadingError> {
        if !matches!(self.pending, Some((current, Pending::Search(_))) if current == id) {
            return None;
        }
        self.pending = None;
        self.pull_spinner = false;
        self.remote_page_limit = limit;
        self.extra_results = extra.into();
        (!success).then_some(LoadingError::RemoteSearchFailed)
    }

    /// A failed remote page leaves its IDs available to retry. The controller
    /// already skips messages it successfully stored before a partial failure.
    pub fn finish(&mut self, id: OperationId, success: bool) -> Option<LoadingError> {
        match self.pending {
            Some((current, Pending::Sync)) if current == id => {
                self.pending = None;
                self.pull_spinner = false;
                return (!success).then_some(LoadingError::SynchronizationFailed);
            }
            Some((current, Pending::FolderPage)) if current == id => {}
            Some((current, Pending::RemotePage(count))) if current == id => {
                if success {
                    self.extra_results.drain(..count);
                }
            }
            _ => return None,
        }
        self.pending = None;
        None
    }

    /// Whether the explicit remote-search action is applicable. Connectivity is
    /// checked on activation, so it does not change menu visibility.
    pub fn can_search_remote(&self, input: LoadingInputs) -> bool {
        input.manual_search
            && input.single_folder
            && input.has_accounts
            && input.push_capable
            && !self.remote_performed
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
