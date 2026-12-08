//! Linux integration for the Mail desktop window.
mod file_lock;
pub(crate) use file_lock::try_exclusive;
pub mod service;
mod maildir_watch;
pub mod worker;

pub fn background(profile: &std::path::Path) -> Result<(), String> {
    worker::serve(profile, || crate::sync::run_pending(profile))
}
