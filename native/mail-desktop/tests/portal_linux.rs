// All portal traffic uses a private D-Bus daemon with service activation disabled.
#![cfg(target_os = "linux")]
#[path = "../src/platform/linux/portal.rs"]
mod portal;

use portal::{Appearance, Watcher};
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::mpsc::{self, Receiver};
use std::time::{Duration, Instant};

const WAIT: Duration = Duration::from_secs(5);

fn fixture(name: &str) -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures").join(name)
}

struct Provider {
    process: Child,
    commands: ChildStdin,
    events: Receiver<String>,
}

impl Provider {
    fn start(mode: &str) -> Self {
        let mut process = Command::new("/usr/bin/python3")
            .arg(fixture("portal_service.py")).arg(mode)
            .stdin(Stdio::piped()).stdout(Stdio::piped()).spawn()
            .expect("start private Settings portal");
        let out = process.stdout.take().unwrap();
        let (tx, events) = mpsc::channel();
        std::thread::spawn(move || {
            for line in BufReader::new(out).lines().map_while(Result::ok) {
                if tx.send(line).is_err() { break; }
            }
        });
        let commands = process.stdin.take().unwrap();
        let provider = Self { process, commands, events };
        provider.expect_event("ready");
        provider
    }

    fn expect_event(&self, event: &str) {
        assert_eq!(self.events.recv_timeout(WAIT).expect("provider event"), event);
    }

    fn change(&mut self) {
        writeln!(self.commands, "change").unwrap();
    }
}

impl Drop for Provider {
    fn drop(&mut self) {
        let _ = writeln!(self.commands, "quit");
        let _ = self.process.wait();
    }
}

fn expect(rx: &Receiver<Appearance>, scheme: Option<u32>, rgb: Option<[f64; 3]>, contrast: Option<u32>) {
    let next = rx.recv_timeout(WAIT)
        .unwrap_or_else(|error| panic!("waiting for scheme {scheme:?}, accent {rgb:?}, contrast {contrast:?}: {error}"));
    assert_eq!((next.color_scheme, next.accent_color, next.contrast), (scheme, rgb, contrast));
}

#[test]
fn settings_portal_restarts_and_delivers_live_updates() {
    if std::env::var_os("MAIL_TEST_PRIVATE_PORTAL_BUS").is_none() {
        let result = Command::new("dbus-run-session")
            .arg("--config-file").arg(fixture("private-session.conf"))
            .arg("--").arg(std::env::current_exe().unwrap())
            .args(["--exact", "settings_portal_restarts_and_delivers_live_updates", "--nocapture"])
            .env("MAIL_TEST_PRIVATE_PORTAL_BUS", "1")
            .status().expect("start private D-Bus daemon");
        assert!(result.success(), "isolated portal test failed: {result}");
        return;
    }
    let mut provider = Provider::start("initial");
    let (tx, rx) = mpsc::channel();
    let watcher = Watcher::start(move |theme| tx.send(theme).unwrap());
    expect(&rx, Some(1), Some([0.125, 0.25, 0.5]), Some(1));
    provider.change();
    expect(&rx, Some(2), Some([0.125, 0.25, 0.5]), Some(1));
    let changed_accent = Some([0.75, 0.5, 0.25]);
    for contrast in [Some(1), Some(0), Some(1), Some(0), None] {
        expect(&rx, Some(2), changed_accent, contrast);
    }
    drop(provider);
    expect(&rx, None, None, None);
    let replacement = Provider::start("replacement");
    expect(&rx, Some(1), Some([0.0, 1.0, 0.0]), Some(0));
    drop(watcher);
    assert_eq!(rx.recv_timeout(WAIT), Err(mpsc::RecvTimeoutError::Disconnected));
    drop(replacement);

    // No portal at startup. When one appears but never answers ReadAll, dropping
    // the watcher must cancel that in-flight call, not wait for its 2s timeout.
    let (tx, rx) = mpsc::channel();
    let watcher = Watcher::start(move |theme| tx.send(theme).unwrap());
    expect(&rx, None, None, None);
    let stalled = Provider::start("stall");
    stalled.expect_event("read pending");
    let started = Instant::now();
    drop(watcher);
    let elapsed = started.elapsed();
    assert!(elapsed < Duration::from_millis(1800), "cancel took {elapsed:?}");
    assert_eq!(rx.recv_timeout(WAIT), Err(mpsc::RecvTimeoutError::Disconnected));
    eprintln!("Cancelled pending ReadAll in {elapsed:?}");
}
