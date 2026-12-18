//! Explicit-device Android diagnostics, without changing SystemUI.
use crate::{Exit, Result};
use regex::Regex;
use signal_hook::{consts::signal::{SIGINT, SIGTERM}, flag, low_level, SigId};
use std::{ffi::{OsStr, OsString}, fs, io::{Read, Seek, SeekFrom}, os::unix::{fs::DirBuilderExt, process::ExitStatusExt}, path::{Path, PathBuf}, process::{Command, ExitStatus, Stdio},
    sync::{Arc, atomic::{AtomicUsize, Ordering}}, thread, time::{Duration, Instant}};

pub(crate) fn exit(code: i32, message: impl Into<String>) -> Box<dyn std::error::Error> {
    Box::new(Exit { code, message: message.into() })
}

pub(crate) fn status_code(status: ExitStatus) -> i32 {
    status.code().unwrap_or_else(|| 128 + status.signal().unwrap_or(0))
}

pub(crate) struct Interrupt {
    status: Arc<AtomicUsize>,
    handles: Vec<SigId>,
}
impl Interrupt {
    pub(crate) fn new() -> Result<Self> {
        let mut this = Self { status: Arc::new(AtomicUsize::new(0)), handles: Vec::new() };
        for (signal, code) in [(SIGINT, 130), (SIGTERM, 143)] {
            this.handles.push(flag::register_usize(signal, this.status.clone(), code)?);
        }
        Ok(this)
    }
    pub(crate) fn check(&self) -> Result<()> {
        match self.exit_code() {
            None => Ok(()),
            Some(code) => Err(exit(code, "Interrupted")),
        }
    }
    pub(crate) fn exit_code(&self) -> Option<i32> {
        let code = self.status.load(Ordering::Relaxed);
        (code != 0).then_some(code as i32)
    }
    fn sleep(&self, duration: Duration) -> Result<()> {
        let start = Instant::now();
        while let Some(left) = duration.checked_sub(start.elapsed()) {
            self.check()?;
            thread::sleep(left.min(Duration::from_millis(100)));
        }
        self.check()
    }
}
impl Drop for Interrupt {
    fn drop(&mut self) {
        for id in self.handles.drain(..) { low_level::unregister(id); }
    }
}

pub(crate) fn adb(serial: impl AsRef<OsStr>) -> Command {
    let mut command = Command::new("adb");
    command.arg("-s").arg(serial);
    command
}

fn capture(command: &mut Command, signal: &Interrupt) -> Result<Vec<u8>> {
    signal.check()?;
    let result = command.stderr(Stdio::inherit()).output();
    signal.check()?;
    let output = result?;
    if !output.status.success() {
        return Err(exit(status_code(output.status), format!("{command:?} failed ({})", output.status)));
    }
    Ok(output.stdout)
}

fn digits(value: &str) -> bool {
    !value.is_empty() && value.bytes().all(|byte| byte.is_ascii_digit())
}

const CYCLE: &str = "For non-default displays, PACKAGE must be the isolated app.smallthings.email.visual fixture.\nUsage: mail-tools app-cycle --serial SERIAL --display ID PACKAGE [ITERATIONS] [LOAD_WAIT_SECONDS]";

struct Running<'a> { serial: &'a str, package: &'a str, attempted: bool }
impl Running<'_> {
    fn stop(&mut self) -> Result<()> {
        let status = adb(self.serial).args(["shell", "am", "force-stop", self.package])
            .stdout(Stdio::null()).status()?;
        if !status.success() {
            return Err(exit(status_code(status), format!("Could not force-stop {} ({status})", self.package)));
        }
        self.attempted = false;
        Ok(())
    }
}
impl Drop for Running<'_> {
    fn drop(&mut self) {
        if self.attempted {
            if let Err(error) = self.stop() { eprintln!("{error}"); }
        }
    }
}

pub fn cycle(args: &[String]) -> Result<()> {
    let (mut serial, mut display): (&str, &str) = ("", "");
    let mut pos = 0;
    let usage = || exit(2, CYCLE);
    while let Some(option) = args.get(pos).map(String::as_str) {
        match option {
            "--serial" | "--display" => {
                let value = args.get(pos + 1).ok_or_else(usage)?;
                if option == "--serial" { serial = value; } else { display = value; }
                pos += 2;
            }
            "-h" | "--help" => { println!("{CYCLE}"); return Ok(()); }
            "--" => { pos += 1; break; }
            option if option.starts_with('-') => return Err(usage()),
            _ => break,
        }
    }
    let [package, rest @ ..] = &args[pos..] else { return Err(usage()); };
    let supplied = |index: usize| rest.get(index).map(String::as_str).filter(|value| !value.is_empty()).unwrap_or("5");
    let iterations = supplied(0);
    let wait = supplied(1);
    if rest.len() > 2 || serial.is_empty() || !digits(display)
        || !Regex::new(r"\A[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+\z")?.is_match(package)
        || !digits(iterations) || iterations.starts_with('0') || !digits(wait)
        || (wait != "0" && wait.starts_with('0')) {
        return Err(usage());
    }
    let iterations: u64 = iterations.parse().map_err(|_| usage())?;
    let wait = Duration::from_secs(wait.parse().map_err(|_| usage())?);
    if display.bytes().any(|byte| byte != b'0') && package != "app.smallthings.email.visual" {
        return Err(exit(2, "A private-display cycle requires the isolated app.smallthings.email.visual fixture; force-stop affects all displays."));
    }

    let signal = Interrupt::new()?;
    let mut app = Running { serial, package, attempted: false };
    let timestamp = Regex::new(r"\A[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{3,}\z")?;
    let crash = Regex::new(r"Process: ([^,]+), PID: [0-9]+")?;
    let child_prefix = format!("{package}:");
    for cycle in 1..=iterations {
        let device_time = capture(adb(serial).args(["shell", "date '+%m-%d %H:%M:%S.%N'"]), &signal)?;
        let stamp = std::str::from_utf8(&device_time)?.trim_end_matches('\n');
        let stamp = stamp.strip_suffix('\r').unwrap_or(stamp);
        if !timestamp.is_match(stamp) { return Err("Unable to record the device log timestamp.".into()); }
        println!("Cycle {cycle}/{iterations}");
        app.attempted = true;
        let start = capture(adb(serial).args(["shell", "am", "start", "-W", "--display", display,
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", package]), &signal)?;
        if !String::from_utf8_lossy(&start).replace('\r', "").lines().any(|line| line == "Status: ok") {
            return Err("Launch did not complete successfully on the specified display.".into());
        }
        signal.sleep(wait)?;
        let log = capture(adb(serial).args(["logcat", "-b", "crash", "-v", "brief", "-d", "-T", &stamp[..18]]), &signal)?;
        if String::from_utf8_lossy(&log).lines().filter_map(|line| crash.captures(line))
            .any(|captures| &captures[1] == package.as_str() || captures[1].starts_with(&child_prefix)) {
            return Err(format!("Detected a crash for {package} in cycle {cycle}.").into());
        }
        let stopped = app.stop();
        signal.check()?;
        stopped?;
        if cycle < iterations { signal.sleep(Duration::from_secs(2))?; }
    }
    println!("Completed {iterations} cycles successfully.");
    Ok(())
}

const SCREENSHOT: &str = "Usage: mail-tools screenshot --serial SERIAL --display PHYSICAL_ID [--output FILE]";

pub fn screenshot_os(args: &[OsString]) -> Result<()> {
    let (mut serial, mut display, mut output) = (OsStr::new(""), OsStr::new(""), OsStr::new(""));
    let mut args = args.iter().map(OsString::as_os_str);
    let usage = || exit(2, SCREENSHOT);
    while let Some(option) = args.next() {
        match option.to_str() {
            Some("--serial" | "--display" | "--output") => {
                let value = args.next().ok_or_else(usage)?;
                match option.to_str() {
                    Some("--serial") => serial = value,
                    Some("--display") => display = value,
                    _ => output = value,
                }
            }
            Some("-h" | "--help") => { println!("{SCREENSHOT}"); return Ok(()); }
            _ => return Err(usage()),
        }
    }
    let display = display.to_str().filter(|display| digits(display)).ok_or_else(usage)?;
    if serial.is_empty() { return Err(usage()); }
    let output = if output.is_empty() {
        PathBuf::from(format!("./adb-screenshots/{}.png", chrono::Local::now().format("%Y-%m-%d_%H-%M-%S")))
    } else { PathBuf::from(output) };
    let directory = output.parent().filter(|path| !path.as_os_str().is_empty()).unwrap_or_else(|| Path::new("."));
    let signal = Interrupt::new()?;
    fs::DirBuilder::new().recursive(true).mode(0o700).create(directory)?;
    let mut temporary = tempfile::Builder::new().prefix(".screencap.").tempfile_in(directory)?;
    signal.check()?;
    let status = adb(serial).args(["exec-out", "screencap", "-d", display, "-p"])
        .stdout(temporary.as_file().try_clone()?).status();
    signal.check()?;
    let status = status?;
    if !status.success() { return Err(exit(status_code(status), "Could not capture the specified display.")); }
    let mut signature = [0_u8; 8];
    let input = temporary.as_file_mut();
    input.seek(SeekFrom::Start(0))?;
    if let Err(error) = input.read_exact(&mut signature) {
        if error.kind() != std::io::ErrorKind::UnexpectedEof { return Err(error.into()); }
        return Err("The specified display did not return a PNG.".into());
    }
    if signature != *b"\x89PNG\r\n\x1a\n" { return Err("The specified display did not return a PNG.".into()); }
    signal.check()?;
    fs::hard_link(temporary.path(), &output)
        .map_err(|error| format!("Could not create screenshot without overwriting {}: {error}", output.display()))?;
    println!("File: {}", output.display());
    Ok(())
}
