//! Linux integration for the Mail desktop window.
pub mod portal;
pub mod service;
mod maildir_watch;
pub mod worker;

pub fn background(profile: &std::path::Path) -> Result<(), String> {
    worker::serve(profile, || crate::sync::run_pending(profile))
}
