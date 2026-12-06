#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

use std::{env, ffi::OsString, path::{Path, PathBuf}, process::ExitCode};
use mail_reader_document::ReaderDocument;
mod body_decode;
mod reader;
mod reader_load;
mod reply;
mod reader_envelope;
mod catalog;
mod draft;
mod profile_path;
mod store;
mod storage;
mod sync;
#[cfg(target_os = "linux")]
#[path = "platform/linux/mod.rs"]
mod linux_platform;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "windows")]
mod windows;
#[cfg(test)]
mod tests;
#[cfg(test)]
mod app_state_tests;

#[cfg(test)]
mod maildir_reply_tests;

pub struct App {
    pub profile: PathBuf,
    store: Option<store::Store>,
    source_file: Option<std::fs::File>,
    reply: Option<reply::Offer>,
    pub folders: Vec<(i64, String)>,
    pub messages: Vec<store::MessageRow>,
    pub folder_id: Option<i64>,
    pub message_id: Option<i64>,
    pub reader: ReaderDocument,
    page: store::PageRequest,
    reader_generation: u64,
    retained_prior_body: bool,
    // Same-message reloads can retain old text while a newer request is pending.
    #[cfg(target_os = "linux")]
    inline_body_applied: bool,
    older: Option<store::MessageCursor>,
    newer: Option<store::MessageCursor>,
    folder_limit: bool,
    pub status: String,
}

impl App {
    pub fn open(path: &Path) -> Self { Self::open_selected(path, None, store::PageRequest::Newest) }

    /// Reopen after import without moving the reader when its selection survived.
    pub fn reload(&mut self) {
        let mut updated = Self::open_selected(&self.profile, self.folder_id, self.page);
        updated.reader_generation = self.reader_generation.wrapping_add(1);
        if self.folder_id == updated.folder_id {
            if let Some((id, row)) = self.message_id.and_then(|id| updated.messages.iter().find(|row| row.0 == id).map(|row| (id,row))) {
                updated.message_id = Some(id);
                let same_header = self.messages.iter().find(|old| old.0 == id).is_some_and(|old|
                    old.1 == row.1 && old.2.sender == row.2.sender && old.2.address == row.2.address
                        && old.2.timestamp_ms == row.2.timestamp_ms);
                if same_header && !self.reader.text.is_empty() {
                    updated.reader = std::mem::take(&mut self.reader);
                    updated.retained_prior_body = true;
                }
            }
        }
        *self = updated;
    }

    pub fn body_text(&self) -> &str { &self.reader.text }

    fn open_selected(path: &Path, folder: Option<i64>, page: store::PageRequest) -> Self {
        let mut app = Self {
            profile: path.to_owned(),
            #[cfg(target_os = "linux")]
            inline_body_applied: false,
            source_file: None, reply: None,
            store: None, folders: vec![], messages: vec![], folder_id: None, message_id: None,
            reader: ReaderDocument::default(), reader_generation: 0, retained_prior_body: false, page: store::PageRequest::Newest, older: None, newer: None, folder_limit: false, status: String::new(),
        };
        if let Err(error) = path.metadata() {
            app.status = if error.kind() == std::io::ErrorKind::NotFound {
                "No account database found. Choose a Maildir or open an existing Mail profile.".into()
            } else {
                "Unable to access the account database.".into()
            };
            return app;
        }
        if let Err(error) = sync::prepare_profile(path) { app.status = error; return app; }
        app.source_file = std::fs::File::open(path).ok();
        match store::Store::open(path).and_then(|store| Ok((store.folder_list()?, store))) {
            Ok(((folders, limited), store)) => {
                app.folder_limit = limited;
                app.store = Some(store);
                app.folders = folders;
                let first = folder.and_then(|id| app.folders.iter().find(|row| row.0 == id))
                    .or_else(|| app.folders.first());
                if let Some(&(id, _)) = first {
                    app.folder_id = Some(id);
                    app.load_page(id, if Some(id) == folder { page } else { store::PageRequest::Newest });
                } else {
                    app.status = "No folders in this account.".into();
                }
            }
            Err(error) => app.status = error,
        }
        app
    }

    pub fn select_folder(&mut self, id: i64) {
        if !self.folders.iter().any(|row| row.0 == id) { return; }
        self.load_page(id, store::PageRequest::Newest);
    }
    pub fn has_older(&self) -> bool { self.older.is_some() }
    pub fn has_newer(&self) -> bool { self.newer.is_some() }
    pub fn turn_page(&mut self, older: bool) {
        let Some(folder) = self.folder_id else { return };
        let request = if older { self.older.map(store::PageRequest::Older) }
                      else { self.newer.map(store::PageRequest::Newer) };
        if let Some(request) = request { self.load_page(folder, request); }
    }
    fn load_page(&mut self, folder: i64, request: store::PageRequest) {
        let Some(store) = self.store.as_ref() else { return };
        let changing_folder = self.folder_id != Some(folder);
        let mut chosen = request;
        let page = store.message_page(folder, request).and_then(|page| {
            if !matches!(request, store::PageRequest::Newest) && page.rows.is_empty() {
                chosen = store::PageRequest::Newest;
                store.message_page(folder, chosen)
            } else { Ok(page) }
        });
        match page {
            Ok(page) => {
                self.folder_id = Some(folder);
                self.message_id = None;
                self.reader = ReaderDocument::default();
                self.retained_prior_body = false;
                self.page = chosen;
                self.older = page.older;
                self.newer = page.newer;
                self.status = if page.rows.is_empty() { "This folder is empty.".into() }
                    else if self.folder_limit { "Showing the first 2,048 folders.".into() }
                    else { String::new() };
                self.messages = page.rows;
            }
            Err(error) => {
                if changing_folder {
                    self.folder_id = Some(folder);
                    self.message_id = None;
                    self.reader = ReaderDocument::default();
                    self.retained_prior_body = false;
                    self.messages.clear();
                    self.page = store::PageRequest::Newest;
                    self.older = None;
                    self.newer = None;
                }
                self.status = error;
            }
        }
    }

    pub(crate) fn begin_reader(&mut self, id: i64) -> Option<reader_load::ReadRequest> {
        let folder = self.folder_id?;
        if !self.messages.iter().any(|row| row.0 == id) { return None; }
        self.reader_generation = self.reader_generation.wrapping_add(1);
        self.reply = None;
        #[cfg(target_os = "linux")]
        { self.inline_body_applied = false; }
        if self.message_id != Some(id) { self.reader = ReaderDocument::default(); self.retained_prior_body = false; }
        self.status.clear();
        self.message_id = Some(id);
        Some(reader_load::ReadRequest { generation: self.reader_generation, folder, id })
    }

    pub(crate) fn reader_header_key(&self) -> Option<reader_load::ReadRequest> {
        if self.retained_prior_body { return None; }
        Some(reader_load::ReadRequest {
            generation: self.reader_generation, folder: self.folder_id?, id: self.message_id?,
        })
    }

    // Check once per CID batch, not per image. SQLite data_version is connection-local:
    // compare the UI Store only with its own published feed, never the worker's revision.
    #[cfg(target_os = "linux")]
    pub(crate) fn accepts_inline_cids(&self, key: reader_load::ReadRequest) -> bool {
        self.inline_body_applied && self.reader_header_key() == Some(key)
            && self.source_file.as_ref().is_some_and(|f| draft::still_at(f, &self.profile).unwrap_or(false))
            && self.store.as_ref().is_some_and(|s| s.check_page_version().is_ok())
    }

    /// Read participants only when the user opens details for this selected publication.
    pub(crate) fn reader_details(&self, key: reader_load::ReadRequest) -> Result<reader_envelope::Envelope, String> {
        if self.reader_header_key() != Some(key) { return Err("The selected message changed.".into()); }
        self.store.as_ref().ok_or("No mail store is open.")?.reader_envelope(key.folder, key.id)
    }

    pub(crate) fn finish_reader(&mut self, result: reader_load::ReadResult) -> bool {
        let req = result.request;
        if self.reader_generation != req.generation || self.folder_id != Some(req.folder) || self.message_id != Some(req.id) { return false; }
        self.retained_prior_body = false;
        self.reply = result.reply;
        #[cfg(target_os = "linux")]
        { self.inline_body_applied = result.scene.as_ref().is_ok_and(|body| !body.inline_cids.is_empty()); }
        match result.scene {
            Ok(body) => { self.reader = body; self.status.clear(); }
            Err(error) => { self.reader = ReaderDocument::default(); self.status = error; }
        }
        true
    }

    #[cfg(test)]
    fn select_message(&mut self, id: i64) {
        let Some(request) = self.begin_reader(id) else { return };
        if let Some(store) = &self.store {
            let scene = store.read_scene(request.folder, id);
            let reply = store.direct_reply(request.folder, request.id, true).ok().flatten()
                .map(|pair| reply::Offer::new(request, pair));
            self.finish_reader(reader_load::ReadResult { request, scene, reply });
        }
    }
}

fn default_profile() -> Result<PathBuf, String> {
    #[cfg(target_os = "linux")]
    let base = env::var_os("XDG_DATA_HOME").map(PathBuf::from).filter(|p| p.is_absolute())
        .or_else(|| env::var_os("HOME").map(|p| PathBuf::from(p).join(".local/share")));
    #[cfg(target_os = "windows")]
    let base = env::var_os("LOCALAPPDATA").map(PathBuf::from);
    Ok(base.ok_or("Cannot locate the application data directory. Use --profile PATH.")?
        .join("app.smallthings.email").join("mail.db"))
}

#[derive(Debug, PartialEq)]
enum Action { Window, Background, ConfigureMaildir(PathBuf), ConfigureImap { host: String, port: u16, account: String, mailbox: String }, Sync, Help, Version }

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
use linux as host;
#[cfg(target_os = "windows")]
use windows as host;

fn launch() -> Result<(), String> {
    let (profile, action) = arguments(env::args_os().skip(1))?;
    match action {
        Action::Help => {
            println!("Usage: email [--profile PATH] [--background | --sync | --maildir DIRECTORY | --imap HOST PORT LABEL MAILBOX | --version | --help]");
            return Ok(());
        }
        Action::Version => { println!("Email {}", env!("CARGO_PKG_VERSION")); return Ok(()); }
        _ => {}
    }
    let profile = match profile { Some(path) => path, None => default_profile()? };
    let profile = std::path::absolute(profile).map_err(|_| "Unable to resolve the account database path.")?;
    // Populate the static label before a reader or sync worker can need it.
    if matches!(action, Action::Window | Action::Background | Action::Sync) {
        catalog::reader_image_label();
    }
    match action {
        Action::Window => host::run(App::open(&profile)),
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

fn main() -> ExitCode {
    match launch() {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => { eprintln!("Email: {error}"); ExitCode::FAILURE }
    }
}

#[cfg(test)]
mod cli_tests {
    use super::*;
    fn parse(args: &[&str]) -> Result<(Option<PathBuf>, Action), String> {
        arguments(args.iter().map(OsString::from))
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
