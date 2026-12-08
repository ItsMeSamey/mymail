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

pub(super) fn pick(root:isize) -> Result<Option<PathBuf>,String> { picker::choose(root) }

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
    let result = sync::refresh_selected(profile, source, || {
        let result = match &request {
            Request::Choose(_) => sync::run_pending(profile),
            Request::Retry(target) => sync::retry_first_maildir_scan(profile, target),
            Request::Refresh(target) => sync::run_pending_selected(profile, target.as_ref()),
        };
        // Rebind an already enabled watcher after registration even if the initial scan failed.
        let wake_failed = source.is_some() && service::wake(profile).is_err();
        let outcome = result?;
        if matches!(outcome, Outcome::NotConfigured) { return Err("Choose a mail source first.".into()); }
        if wake_failed { return Ok(Some("Background sync needs attention.".into())); }
        if matches!(outcome, Outcome::Synced { .. }) { Ok(None) }
        else { Ok(Some("More messages are available. Refresh to continue.".into())) }
    });
    Reply { kind, result }
}
