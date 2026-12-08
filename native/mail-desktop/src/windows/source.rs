//! Explicit source selection and finite sync. Filesystem/database operations
//! run outside the message loop and never borrow a view.
use super::job;
mod picker;
use super::service;
use crate::sync::{self, Outcome};
use std::path::{Path, PathBuf};

pub(super) const COMPLETED: u32 = 0x8050;

#[link(name="user32")]
unsafe extern "system" { fn PostMessageW(hwnd:isize, msg:u32, w:usize, l:isize)->i32; }

#[derive(Clone, Copy)]
pub(super) enum Pick { Maildir, ExistingAccount { visit: u64 }, SwitchAccount { visit: u64, title: &'static str } }

pub(super) fn pick(root: isize, request: Pick) -> Result<Option<PathBuf>, String> {
    picker::choose(root, match request {
        Pick::Maildir => None,
        Pick::ExistingAccount { .. } => Some(crate::catalog::OPEN_ACCOUNT_FILE),
        Pick::SwitchAccount { title, .. } => Some(title),
    })
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Kind { Choose, Retry, Refresh }
pub(super) struct Reply {
    pub(super) kind: Kind,
    pub(super) result: Result<Option<String>,sync::RefreshError>,
}
enum Request {
    Choose(PathBuf),
    Retry(sync::FirstMaildirScan),
    Refresh(Option<sync::ManualMaildirTarget>),
}
pub(super) struct Actions(job::Job<Reply>);
impl Actions {
    pub(super) fn new(root:isize) -> Self { Self(job::Job::new(root)) }
    pub(super) fn busy(&self) -> bool { self.0.busy() }
    #[cfg(test)]
    pub(super) fn reserve_without_worker(&self) { assert!(self.0.begin().unwrap().is_some()); }

    pub(super) fn retire(&self) { self.0.retire(); }
    pub(super) fn ready_token(&self) -> Option<usize> { self.0.ready() }
    pub(super) fn finish(&self, token:usize) -> Option<Reply> { self.0.take(token) }
    pub(super) fn choose(&mut self, profile:&Path, selected:PathBuf) -> Result<bool,String> {
        self.start(profile, Request::Choose(selected))
    }
    pub(super) fn retry(&mut self, profile:&Path, target:sync::FirstMaildirScan) -> Result<bool,String> {
        self.start(profile, Request::Retry(target))
    }
    pub(super) fn refresh(&mut self, profile:&Path, target:Option<sync::ManualMaildirTarget>) -> Result<bool,String> {
        self.start(profile, Request::Refresh(target))
    }
    fn start(&mut self, profile:&Path, request:Request) -> Result<bool,String> {
        let Some(job) = self.0.begin()? else { return Ok(false) };
        let token = job.token;
        let profile = profile.to_owned();
        let thread = std::thread::Builder::new().name("mail-refresh".into()).spawn(move || {
            let result = refresh(&profile, request);
            job.complete(result, |window, token| unsafe {
                // A full/closed queue cannot leak a payload. A still-live
                // window can pick up its answer on the next menu interaction.
                PostMessageW(window, COMPLETED, token, 0);
            });
        });
        if let Err(error) = thread {
            self.0.cancel(token);
            return Err(format!("Could not start Mail refresh: {error}"));
        }
        Ok(true)
    }
}
fn refresh(profile:&Path, request:Request) -> Reply {
    let (kind, source) = match &request {
        Request::Choose(path) => (Kind::Choose, Some(path.as_path())),
        Request::Retry(_) => (Kind::Retry, None),
        Request::Refresh(_) => (Kind::Refresh, None),
    };
    let result = sync::refresh_selected(profile, source, |chosen| scan(profile, &request, chosen, service::wake));
    Reply { kind, result }
}

fn scan(profile: &Path, request: &Request, chosen: Option<&sync::RegisteredMaildir>,
    wake: impl FnOnce(&Path) -> Result<(), String>) -> Result<Option<String>, String> {
    let (outcome, wake_failed) = match request {
        Request::Choose(_) => {
            let chosen = chosen.ok_or("No selected Maildir registration.")?;
            let result = chosen.scan(profile);
            // Even a failed first scan should rebind an already-enabled watcher,
            // but never ask it to wake for a registration that replaced this one.
            let wake_failed = chosen.is_current(profile) && wake(profile).is_err();
            (result?, wake_failed)
        }
        Request::Retry(target) => (sync::retry_first_maildir_scan(profile, target)?, false),
        Request::Refresh(target) => (sync::run_pending_selected(profile, target.as_ref())?, false),
    };
    if matches!(outcome, Outcome::NotConfigured) { return Err("Choose a mail source first.".into()); }
    if wake_failed { return Ok(Some("Background sync needs attention.".into())); }
    if matches!(outcome, Outcome::Synced { .. }) { Ok(None) }
    else { Ok(Some("More messages are available. Refresh to continue.".into())) }
}

#[cfg(test)]
#[test]
fn choosing_rebinds_only_the_registered_maildir_and_keeps_primary_scan_errors() {
    use crate::tests::{Fixture, LINKED_MAILDIR_MESSAGE};
    use std::{cell::Cell, ffi::CString, fs};
    let fixture = Fixture::new();
    let profile = fixture.path();
    let original = profile.with_file_name("selected");
    let replacement = profile.with_file_name("other");
    let other_db = profile.with_file_name("other.db");
    for path in [&original, &replacement] {
        for part in ["cur", "new", "tmp"] { fs::create_dir_all(path.join(part)).unwrap(); }
    }
    let request = Request::Choose(original.clone());
    let wakes = Cell::new(0);
    let wake = |path: &Path| {
        assert_eq!(path, profile.as_path());
        wakes.set(wakes.get() + 1);
        Err("Synthetic watcher failure".into())
    };
    for file in ["new/same", "cur/same!2,S"] { fs::write(original.join(file), LINKED_MAILDIR_MESSAGE).unwrap(); }
    let choose = || sync::refresh_selected(&profile, Some(&original), |chosen| scan(&profile, &request, chosen, wake));
    let failed = choose().unwrap_err();
    assert!(failed.maildir_registered);
    assert_eq!(failed.message, "Could not read the complete Maildir snapshot.");
    assert_eq!(wakes.get(), 1);

    fs::remove_file(original.join("cur/same!2,S")).unwrap();
    let note = choose().unwrap_or_else(|e| panic!("{}", e.message));
    assert_eq!(note.as_deref(), Some("Background sync needs attention."));
    assert_eq!(wakes.get(), 2);

    sync::configure_maildir(&other_db, &replacement).unwrap();
    fs::write(replacement.join("new/foreign"), b"Subject: Not the chosen Maildir\r\n\r\nReplacement body.").unwrap();
    let stale = sync::refresh_selected(&profile, Some(&original), |chosen| {
        // The selected registration just committed. A different live binding
        // now occupies the same profile before the normal Windows scan runs.
        fixture.exec(&CString::new(format!(
            "ATTACH DATABASE '{}' AS other; UPDATE main.mirror SET source=(SELECT source FROM other.mirror),
             first_scan_pending=1; DETACH DATABASE other;", other_db.to_str().unwrap().replace("'", "''")
        )).unwrap());
        scan(&profile, &request, chosen, wake)
    }).unwrap_err();
    assert!(!stale.maildir_registered);
    assert_eq!(wakes.get(), 2, "no service request for a replacement");
    let current = crate::App::open(&profile);
    assert!(current.maildir_first_scan_pending());
    assert!(!current.messages.iter().any(|row| row.1 == "Not the chosen Maildir"));
}
