//! Opt-in, per-user background sync, using the same executable at login and
//! on explicit activation. Each session/profile has at most one live worker.
mod kernel;
mod registration;
mod registry;

use kernel::{DirectoryChanges, Event, Gate};
use std::env;
use std::os::windows::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::process::Command;

struct Profile {
    path: PathBuf,
    key: Vec<u16>,
    gate: Vec<u16>,
    active: Vec<u16>,
    failed: Vec<u16>,
    more: Vec<u16>,
}

fn wide(s: &str) -> Vec<u16> { s.encode_utf16().chain(Some(0)).collect() }

impl Profile {
    fn new(path: &Path) -> Result<Self, String> {
        let path = std::path::absolute(path).map_err(|e| e.to_string())?;
        let home = env::var_os("LOCALAPPDATA").ok_or("Cannot find the user application directory.")?;
        // Stable across releases. Distinguish path and user even within one session.
        let mut id = 0xcbf29ce484222325u64;
        for c in home.encode_wide().chain(Some(0)).chain(path.as_os_str().encode_wide()) {
            id = (id ^ u64::from(c)).wrapping_mul(0x100000001b3);
        }
        let stem = format!("SmallThingz.Mail.{id:016x}");
        Ok(Self {
            path, key: wide(&stem), gate: wide(&format!(r"Local\{stem}.gate")),
            active: wide(&format!(r"Local\{stem}.active")),
            failed: wide(&format!(r"Local\{stem}.failed")),
            more: wide(&format!(r"Local\{stem}.more")),
        })
    }

    fn command(&self, executable: &Path) -> Result<Vec<u16>, String> {
        registration::command(
            &executable.as_os_str().encode_wide().collect::<Vec<_>>(),
            &self.path.as_os_str().encode_wide().collect::<Vec<_>>(),
        )
    }

    fn configured(&self) -> Result<bool, String> {
        let Some(stored) = registry::read(&self.key)? else { return Ok(false) };
        let exe = env::current_exe().map_err(|e| e.to_string())?;
        Ok(stored == self.command(&exe)?)
    }
}

pub struct State {
    pub enabled: bool,
    pub running: bool,
    pub failed: bool,
    pub more: bool,
}

/// Observe one coherent settings snapshot. No registration or wake takes place.
/// A registration left by a moved installation can still be removed in Settings.
pub fn state(path: &Path) -> Result<State, String> {
    let p = Profile::new(path)?;
    let _gate = Gate::lock(&p.gate)?;
    let enabled = registry::read(&p.key)?.is_some();
    let running = Event::open(&p.active)?.is_some();
    Ok(State {
        enabled,
        running,
        failed: running && Event::open(&p.failed)?.is_some(),
        more: running && Event::open(&p.more)?.is_some(),
    })
}

fn start(exe: &Path, profile: &Path, worker: Option<Event>) -> Result<(), String> {
    match worker {
        Some(event) => event.signal(),
        None => Command::new(exe).arg("--background").arg("--profile").arg(profile)
            .spawn().map(|_| ()).map_err(|e| e.to_string()),
    }
}

/// Change startup registration only in response to a user action.
pub fn set_enabled(path: &Path, enable: bool) -> Result<(), String> {
    let p = Profile::new(path)?;
    let _gate = Gate::lock(&p.gate)?;
    let worker = Event::open(&p.active)?;
    if !enable {
        registry::remove(&p.key)?;
        if let Some(event) = worker { event.signal()?; }
        return Ok(());
    }
    let exe = env::current_exe().map_err(|e| e.to_string())?;
    let command = p.command(&exe)?;
    let old = registry::read(&p.key)?;
    if old.as_ref().is_some_and(|previous| previous != &command) {
        return Err("This Mail profile is registered to a different executable. Disable that registration first.".into());
    }
    if old.is_none() { registry::write(&p.key, &command)?; }
    if let Err(start_error) = start(&exe, &p.path, worker) {
        if old.is_none() {
            if let Err(error) = registry::remove(&p.key) {
                return Err(format!("Background start failed ({start_error}); restoring the prior setting failed ({error})."));
            }
        }
        return Err(start_error);
    }
    Ok(())
}

/// Wake or restart an opted-in worker after source configuration or explicit retry.
/// This cannot create a login registration or enable a disabled service.
pub fn wake(path: &Path) -> Result<(), String> {
    let p = Profile::new(path)?;
    let _gate = Gate::lock(&p.gate)?;
    if !p.configured()? { return Ok(()); }
    let exe = env::current_exe().map_err(|e| e.to_string())?;
    start(&exe, &p.path, Event::open(&p.active)?)
}

pub fn background(path: &Path) -> Result<(), String> {
    let p = Profile::new(path)?;
    let active = {
        let _gate = Gate::lock(&p.gate)?;
        if !p.configured()? || Event::open(&p.active)?.is_some() { return Ok(()); }
        Event::create(&p.active)?
    };
    let mut failed = None;
    let mut more = None;
    let mut wake = kernel::Wake::Control;
    let mut watched = None;
    loop {
        {
            let _gate = Gate::lock(&p.gate)?;
            if !p.configured()? {
                // A concurrent enable can start the successor once this gate is released.
                drop(failed);
                drop(more);
                drop(active);
                return Ok(());
            }
        }
        let mut dirs = Vec::with_capacity(3);
        let mut observation_failed = false;
        // Only explicit activation can choose a source. A Maildir change
        // belongs to the original file even if its path has been reused.
        if matches!(wake, kernel::Wake::Control) {
            watched = match crate::sync::RegisteredMaildir::watched(&p.path) {
                Ok(value) => value,
                Err(_) => { observation_failed = true; None }
            };
        }
        if let Some(selected) = &watched {
            if selected.is_current(&p.path) {
                let source = selected.target.source.as_path();
                for result in [DirectoryChanges::maildir_root(source),
                               DirectoryChanges::open(&source.join("cur")),
                               DirectoryChanges::open(&source.join("new"))] {
                    match result {
                        Ok(change) => dirs.push(change),
                        Err(_) => observation_failed = true,
                    }
                }
            } else { observation_failed = true; }
        }
        // Arm before scanning so a change during reconciliation queues another pass.
        // Unconfigured workers sleep on the control event until a setting changes.
        let outcome = match &watched {
            Some(selected) if !dirs.is_empty() || selected.is_current(&p.path) => selected.sync_watched(&p.path),
            None if matches!(wake, kernel::Wake::Control) && !observation_failed => crate::sync::run_automatic(&p.path),
            _ => Err(crate::store::SOURCE_CHANGED.into()),
        };
        let sync_failed = outcome.is_err() || observation_failed;
        let needs_continuation = matches!(outcome, Ok(crate::sync::Outcome::MoreAvailable { .. }));
        if sync_failed != failed.is_some() || needs_continuation != more.is_some() {
            let _gate = Gate::lock(&p.gate)?;
            fn mark(slot: &mut Option<Event>, wanted: bool, name: &[u16]) -> Result<(), String> {
                if wanted != slot.is_some() {
                    *slot = if wanted { Some(Event::create(name)?) } else { None };
                }
                Ok(())
            }
            mark(&mut failed, sync_failed, &p.failed)?;
            mark(&mut more, needs_continuation, &p.more)?;
        }
        // One bounded batch per activation. IMAP has no directory handles:
        // its durable checkpoint is resumed by an explicit wake, never by polling.
        wake = kernel::wait(&active, &dirs)?;
    }
}
