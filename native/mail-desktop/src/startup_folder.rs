//! Per-account startup target for an already admitted folder publication.
use crate::{draft, store, App};
use std::{fmt::Write, sync::Arc};

#[derive(Default)]
pub(super) struct StartupState {
    pub(super) available: bool,
    pub(super) resolved: bool,
    choice: StartupChoice,
    pub(super) version: i64,
    pub(super) generation: i64,
}

#[derive(Clone, Default)]
enum StartupChoice {
    #[default] Automatic,
    Saved { id: i64, server: Arc<str>, visible: bool },
    Invalid,
}

impl StartupChoice {
    fn from_token(token: &str, file_tag: &str) -> Option<Self> {
        if token.len() > 8288 { return None; }
        let (number, encoded) = token.split_once(':')?;
        let id: i64 = number.parse().ok()?;
        let (tag, hex) = encoded.split_once(':')?;
        if id <= 0 || !number.starts_with(|c: char| ('1'..='9').contains(&c)) || tag != file_tag
            || hex.is_empty() || hex.len() > 8192 || hex.len() % 2 != 0 {
            return None;
        }
        let digit = |b| match b {
            b'0'..=b'9' => Some(b - b'0'),
            b'a'..=b'f' => Some(b - b'a' + 10),
            _ => None,
        };
        let bytes = hex.as_bytes().chunks_exact(2).map(|pair| Some(digit(pair[0])? * 16 + digit(pair[1])?))
            .collect::<Option<Vec<_>>>()?;
        let server = std::str::from_utf8(&bytes).ok()?;
        if server.contains('\0') { return None; }
        Some(Self::Saved { id, server: Arc::from(server), visible: false })
    }

    fn resolve(&mut self, app: &App) {
        if let Self::Saved { id, server, visible } = self {
            *visible = app.startup_folder_available() && app.startup_server(*id) == Some(server.as_ref());
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum RestoreOutcome { Ready, FolderNotFound }

impl App {
    pub(crate) fn startup_folder_available(&self) -> bool { self.startup.available }
    pub(crate) fn startup_folder_revision(&self) -> i64 { self.startup.generation }
    pub(crate) fn startup_folder_id(&self) -> Option<i64> {
        if let StartupChoice::Saved { id, visible: true, .. } = &self.startup.choice { Some(*id) } else { None }
    }
    pub(crate) fn startup_folder_unavailable(&self) -> bool {
        matches!(self.startup.choice, StartupChoice::Invalid | StartupChoice::Saved { visible: false, .. })
    }

    pub(super) fn inherit_startup_folder(&mut self, old: &Self) {
        let mut choice = old.startup.choice.clone();
        choice.resolve(self);
        self.startup.choice = choice;
        self.startup.resolved = true;
    }

    pub(super) fn startup_server(&self, id: i64) -> Option<&str> {
        self.folders.iter().find(|row| row.id == id)?.startup_server()
    }

    pub(super) fn retains_folder(&self, previous: &Self, id: i64) -> bool {
        previous.startup_server(id).is_none_or(|server| self.startup_server(id) == Some(server))
    }

    pub(crate) fn can_set_startup_folder(&self, id: i64) -> bool {
        self.startup_folder_available() && self.startup_server(id).is_some()
    }

    fn startup_key(&self) -> Result<(String, String), String> {
        if !self.startup_folder_available() { return Err("Startup folder is unavailable for this account.".into()); }
        let store = self.store.as_ref().ok_or(store::ACCOUNT_FILE_UNVERIFIED)?;
        let held = self.source_file.as_deref().ok_or(store::ACCOUNT_FILE_UNVERIFIED)?;
        store.check_foreground_file(held, &self.profile)?;
        if self.startup.version != store.data_version()? {
            return Err("The folder list changed. Refresh the Inbox.".into());
        }
        let tag = draft::preference_file_tag(held).map_err(|_| store::ACCOUNT_FILE_UNVERIFIED)?;
        let key = self.admitted_preference_name(&format!("startup-folder-{tag}-"))?;
        Ok((key, tag))
    }

    pub(crate) fn startup_folder_pref_key(&self) -> Result<String, String> {
        self.startup_key().map(|(key, _)| key)
    }

    /// Read the current preference for an explicit Settings visit. Unlike startup
    /// restore, this never selects a folder or replaces the reader's page.
    pub(crate) fn inspect_startup_folder(&mut self, read: impl FnOnce(&str) -> Result<Option<String>, String>)
        -> Result<(String, Option<String>), String> {
        let (key, tag) = self.startup_key()?;
        let value = read(&key)?;
        self.startup.choice = self.stored_startup_choice(value.as_deref(), &tag);
        Ok((key, value))
    }

    fn stored_startup_choice(&self, stored: Option<&str>, tag: &str) -> StartupChoice {
        let Some(token) = stored else { return StartupChoice::Automatic };
        let mut choice = StartupChoice::from_token(token, tag).unwrap_or(StartupChoice::Invalid);
        choice.resolve(self);
        choice
    }

    fn startup_token(id: i64, tag: &str, server: &str) -> String {
        let mut token = format!("{id}:{tag}:");
        token.reserve(2 * server.len());
        for byte in server.as_bytes() { write!(token, "{byte:02x}").unwrap(); }
        token
    }

    pub(crate) fn set_startup_folder_with(&mut self, id: Option<i64>,
        persist: impl FnOnce(&str, Option<&str>) -> Result<(), String>) -> Result<(), String> {
        let (key, tag) = self.startup_key()?;
        let choice = if let Some(id) = id {
            let server = self.startup_server(id).ok_or("Folder is unavailable.")?;
            let token = Self::startup_token(id, &tag, server);
            persist(&key, Some(&token))?;
            StartupChoice::Saved { id, server: Arc::from(server), visible: true }
        } else {
            persist(&key, None)?;
            StartupChoice::Automatic
        };
        self.startup.choice = choice;
        self.startup.resolved = true;
        Ok(())
    }

    /// Resolve the host preference once, before presenting a newly admitted account.
    /// A refresh retains the active selection, independently of the next-launch preference.
    pub(crate) fn restore_startup_folder(&mut self, stored: Option<&str>) -> Result<RestoreOutcome, String> {
        if self.startup.resolved { return Ok(RestoreOutcome::Ready); }
        let Some(token) = stored else {
            self.startup.choice = StartupChoice::Automatic;
            self.startup.resolved = true;
            return Ok(RestoreOutcome::Ready);
        };
        let (key, tag) = self.startup_key()?;
        let choice = self.stored_startup_choice(Some(token), &tag);
        let StartupChoice::Saved { id, visible: true, .. } = choice else {
            self.startup.choice = choice;
            self.startup.resolved = true;
            return Ok(RestoreOutcome::FolderNotFound);
        };
        if self.folder_id != Some(id) {
            let store = self.store.as_ref().ok_or(store::ACCOUNT_FILE_UNVERIFIED)?;
            let (request, page) = store.reordered_page(id, None, self.inbox_sort)?;
            if self.startup_folder_pref_key()? != key { return Err(store::ACCOUNT_FILE_CHANGED.into()); }
            self.install_page(id, request, page);
        }
        self.startup.choice = choice;
        self.startup.resolved = true;
        Ok(RestoreOutcome::Ready)
    }
}
