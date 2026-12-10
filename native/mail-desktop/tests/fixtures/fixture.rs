//! Standalone Linux fixture executable. No production entry points or live profiles.
//!
//! From `native/mail-desktop`, with the Linux fixture dependencies installed:
//! - `cargo build --features desktop-fixtures --bin email --bin mail-desktop-fixture`
//! - `target/debug/mail-desktop-fixture service-settings target/debug/email`
//! - `rustc --edition=2021 install-linux-menu.rs -o target/debug/install-linux-menu`
//! - `target/debug/mail-desktop-fixture menu target/debug/install-linux-menu`
//!   (includes the menu cache and handler scenarios, also available as
//!   `menu-cache` and `menu-handlers` with the same installer argument).
//! - `cargo test --features desktop-fixtures --test portal_linux`
#[cfg(target_os = "linux")]
mod menu;
#[cfg(target_os = "linux")]
mod menu_cache;
#[cfg(target_os = "linux")]
mod menu_handlers;
#[cfg(target_os = "linux")]
mod portal;
#[cfg(target_os = "linux")]
mod service;
#[cfg(target_os = "linux")]
mod systemctl;

#[cfg(target_os = "linux")]
pub(crate) use common::*;

#[cfg(target_os = "linux")]
mod common {
    use std::fs::{self, DirBuilder};
    use std::io;
    use std::ops::{Deref, DerefMut};
    use std::os::unix::fs::DirBuilderExt;
    use std::path::{Path, PathBuf};
    use std::process::{Child, Command};
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::time::{Duration, Instant};

    pub(crate) type Result<T = ()> = std::result::Result<T, Box<dyn std::error::Error>>;

    pub(crate) struct TempDir(PathBuf);

    impl TempDir {
        pub(crate) fn new(label: &str) -> io::Result<Self> {
            static NEXT: AtomicU64 = AtomicU64::new(0);
            if label.is_empty() || !label.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'-') {
                return Err(io::Error::new(io::ErrorKind::InvalidInput, "invalid fixture directory label"));
            }
            let parent = std::env::temp_dir().canonicalize()?;
            for _ in 0..256 {
                let n = NEXT.fetch_add(1, Ordering::Relaxed);
                let path = parent.join(format!("mail-fixture-{label}-{}-{n}", std::process::id()));
                match DirBuilder::new().mode(0o700).create(&path) {
                    Ok(()) => return Ok(Self(path)),
                    Err(error) if error.kind() == io::ErrorKind::AlreadyExists => continue,
                    Err(error) => return Err(error),
                }
            }
            Err(io::Error::new(io::ErrorKind::AlreadyExists, "fixture directory names exhausted"))
        }

        pub(crate) fn path(&self) -> &Path { &self.0 }
    }

    impl Drop for TempDir {
        fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
    }

    pub(crate) struct KillOnDrop(Child);

    impl KillOnDrop {
        pub(crate) fn spawn(command: &mut Command) -> io::Result<Self> { command.spawn().map(Self) }
    }

    impl Deref for KillOnDrop {
        type Target = Child;
        fn deref(&self) -> &Child { &self.0 }
    }

    impl DerefMut for KillOnDrop {
        fn deref_mut(&mut self) -> &mut Child { &mut self.0 }
    }

    impl Drop for KillOnDrop {
        fn drop(&mut self) {
            // A still-owned child cannot have its PID recycled before reaping.
            if matches!(self.0.try_wait(), Ok(None)) {
                let pid = self.0.id() as libc::pid_t;
                // SAFETY: pid is the positive process ID of our own child.
                if unsafe { libc::kill(pid, libc::SIGTERM) } == 0 {
                    let deadline = Instant::now() + Duration::from_secs(3);
                    loop {
                        match self.0.try_wait() {
                            Ok(Some(_)) => return,
                            Ok(None) => (),
                            Err(_) => break,
                        }
                        let remaining = deadline.saturating_duration_since(Instant::now());
                        if remaining.is_zero() {
                            break;
                        }
                        std::thread::sleep(remaining.min(Duration::from_millis(25)));
                    }
                }
            }
            let _ = self.0.kill();
            let _ = self.0.wait();
        }
    }

    pub(crate) fn checked(command: &mut Command) -> Result {
        let status = command.status()?;
        if !status.success() { return Err(format!("{command:?} exited with {status}").into()); }
        Ok(())
    }

    pub(crate) fn fixture_exe() -> io::Result<PathBuf> { std::env::current_exe()?.canonicalize() }
}

#[cfg(target_os = "linux")]
fn launch_service_settings(binary: &std::path::Path) -> Result {
    use std::fs::DirBuilder;
    use std::os::unix::fs::{symlink, DirBuilderExt};
    use std::process::Command;

    let executable = fixture_exe()?;
    let binary = binary.canonicalize()?;
    let temp = TempDir::new("service-settings")?;
    let home = temp.path();
    let runtime = home.join("run");
    let manager = home.join("bin");
    DirBuilder::new().mode(0o700).create(&runtime)?;
    DirBuilder::new().mode(0o700).create(&manager)?;
    symlink(&executable, manager.join("systemctl"))?;

    checked(Command::new("xvfb-run")
        .args(["-a", "dbus-run-session", "--"])
        .arg(executable)
        .arg("service-settings-inner")
        .arg(binary)
        .env("HOME", home)
        .env("MAIL_SERVICE_TEST_HOME", home)
        .env("XDG_RUNTIME_DIR", runtime)
        .env("XDG_CONFIG_HOME", home.join("config"))
        .env("XDG_DATA_HOME", home.join("data"))
        .env("XDG_CACHE_HOME", home.join("cache"))
        .env("XDG_STATE_HOME", home.join("state"))
        .env_remove("DBUS_SESSION_BUS_ADDRESS")
        .env_remove("AT_SPI_BUS_ADDRESS")
        .env_remove("NO_AT_BRIDGE")
        .env_remove("WAYLAND_DISPLAY")
        .env_remove("SESSION_MANAGER")
        .env("LC_ALL", "C.UTF-8")
        .env("LANGUAGE", "en")
        .env("GDK_BACKEND", "x11")
        .env("GSETTINGS_BACKEND", "memory"))
}

#[cfg(target_os = "linux")]
fn dispatch() -> Result<u8> {
    use std::ffi::OsStr;
    use std::path::Path;
    let mut args = std::env::args_os();
    let invoked = args.next().ok_or("missing fixture executable name")?;
    let rest: Vec<_> = args.collect();
    if Path::new(&invoked).file_name() == Some(OsStr::new("systemctl")) {
        return systemctl::run(&rest);
    }
    if let Some(result) = menu::marker_mode(&invoked, &rest) {
        result?;
        return Ok(0);
    }
    match rest.as_slice() {
        [command, args @ ..] if command == "systemctl" => return systemctl::run(args),
        [command, mode] if command == "portal" => {
            portal::run(mode.to_str().ok_or("portal mode must be UTF-8")?)?;
        }
        [command, path] if command == "service-settings" => launch_service_settings(Path::new(path))?,
        [command, args @ ..] if command == "service-settings-inner" => service::run(args)?,
        [command, path] if command == "menu" => {
            let installer = Path::new(path).canonicalize()?;
            menu::run(&installer)?;
            menu_cache::run(&installer)?;
            menu_handlers::run(&installer)?;
        }
        [command, path] if command == "menu-cache" => menu_cache::run(Path::new(path))?,
        [command, path] if command == "menu-handlers" => menu_handlers::run(Path::new(path))?,
        [command, args @ ..] if command == "menu-check" => menu::check_menu(args)?,
        [command, args @ ..] if command == "menu-cache-check" => menu_cache::check(args)?,
        [command, args @ ..] if command == "menu-handlers-check" => menu_handlers::check(args)?,
        _ => return Err("usage: mail-desktop-fixture portal <mode> | service-settings <email-bin> | menu <installer> | menu-cache <installer> | menu-handlers <installer> | systemctl <arguments>".into()),
    }
    Ok(0)
}

#[cfg(target_os = "linux")]
fn main() -> std::process::ExitCode {
    match dispatch() {
        Ok(code) => std::process::ExitCode::from(code),
        Err(error) => {
            eprintln!("mail-desktop-fixture: {error}");
            std::process::ExitCode::FAILURE
        }
    }
}

#[cfg(not(target_os = "linux"))]
fn main() -> std::process::ExitCode {
    eprintln!("mail-desktop-fixture requires Linux");
    std::process::ExitCode::FAILURE
}
