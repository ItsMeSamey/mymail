//! Run the existing SDK/Gradle pipeline on the cloud Debian builder.

use crate::{Exit, Result, device_util::{Interrupt, exit, status_code}};
use sha2::{Digest, Sha256};
use std::{
    env, ffi::{OsStr, OsString}, fs::{self, File, OpenOptions},
    io::{self, Read, Write},
    os::{fd::OwnedFd, unix::{ffi::OsStrExt, fs::PermissionsExt, net::UnixStream, process::CommandExt}},
    path::{Path, PathBuf}, process::{Child, Command, ExitStatus, Stdio},
    thread, time::{Duration, Instant},
};

fn java_path() -> Result<PathBuf> {
    let executable = |path: &Path| fs::metadata(path)
        .is_ok_and(|metadata| metadata.is_file() && metadata.permissions().mode() & 0o111 != 0);
    let path = env::var_os("JAVA_HOME").filter(|home| !home.is_empty())
        .map(|home| PathBuf::from(home).join("bin/java"))
        .or_else(|| env::var_os("PATH").and_then(|path| {
            env::split_paths(&path).map(|dir| dir.join("java")).find(|path| executable(path))
        }));
    path.filter(|path| executable(path))
        .ok_or_else(|| "Set JAVA_HOME or install Java 21 or newer on PATH.".into())
}

fn sdk_path() -> Result<PathBuf> {
    let path = ["EMAIL_ANDROID_SDK", "ANDROID_HOME", "ANDROID_SDK_ROOT"].iter()
        .find_map(|key| env::var_os(key).filter(|value| !value.is_empty())).map(PathBuf::from);
    let path = path.filter(|path| ["android-37", "android-37.0"].iter()
        .any(|version| path.join("platforms").join(version).join("android.jar").is_file()))
        .ok_or("Set EMAIL_ANDROID_SDK or ANDROID_HOME to an SDK with Android platform 37.")?;
    Ok(path.canonicalize()?)
}

fn gradle(root: &Path, sdk: &Path) -> Command {
    let mut command = Command::new(root.join("gradlew"));
    command.current_dir(root).env("ANDROID_HOME", sdk).env("ANDROID_SDK_ROOT", sdk);
    command
}

fn git(root: &Path, argv: &[&str], interrupted: &Interrupt) -> Result<Vec<u8>> {
    let (status, mut text) = capture(Command::new("git").current_dir(root).args(argv), false, interrupted)?;
    if !status.success() {
        return Err(exit(status_code(status), format!("git {argv:?} failed")));
    }
    while text.last() == Some(&b'\n') { text.pop(); }
    Ok(text)
}

fn phase_line(receipt: &Path, phase: &str, status: i32) -> Result<()> {
    writeln!(OpenOptions::new().create(true).append(true).open(receipt.join("status"))?,
        "{phase} exit={status}")?;
    Ok(())
}

fn verify_source(root: &Path, revision: &str, interrupted: &Interrupt) -> Result<()> {
    let head = git(root, &["rev-parse", "HEAD"], interrupted)?;
    let changes = git(root, &["status", "--porcelain", "--untracked-files=all"], interrupted)?;
    if head != revision.as_bytes() || !changes.is_empty() {
        return Err(format!("Delivery requires the same clean revision throughout: {revision}").into());
    }
    Ok(())
}

/// One owned process group. Keep the leader unreaped until signal forwarding
/// is finished so the kernel cannot recycle its ID under a group signal.
struct PhaseChild(Option<Child>);

impl PhaseChild {
    fn pid(&self) -> libc::pid_t {
        self.0.as_ref().expect("phase child not yet reaped").id() as libc::pid_t
    }

    fn signal(&self, signal: libc::c_int) -> io::Result<()> {
        // SAFETY: the negative ID targets the separate group of the owned,
        // unreaped direct child created with process_group(0).
        if unsafe { libc::kill(-self.pid(), signal) } == 0 {
            return Ok(());
        }
        let error = io::Error::last_os_error();
        if error.raw_os_error() == Some(libc::ESRCH) { Ok(()) } else { Err(error) }
    }

    fn exited(&self) -> io::Result<bool> {
        // SAFETY: waitid writes siginfo to a valid zeroed buffer. WNOWAIT leaves
        // the direct child waitable and its PID reserved for any cleanup signal.
        let mut info: libc::siginfo_t = unsafe { std::mem::zeroed() };
        loop {
            if unsafe { libc::waitid(libc::P_PID, self.pid() as libc::id_t, &mut info,
                libc::WEXITED | libc::WNOHANG | libc::WNOWAIT) } == 0 {
                // No waitable child sets si_pid to zero on Linux.
                return Ok(unsafe { info.si_pid() } != 0);
            }
            let error = io::Error::last_os_error();
            if error.kind() != io::ErrorKind::Interrupted { return Err(error); }
        }
    }

    fn reap(&mut self) -> io::Result<ExitStatus> {
        let status = self.0.as_mut().expect("phase child not yet reaped").wait()?;
        self.0 = None;
        Ok(status)
    }
}

impl Drop for PhaseChild {
    fn drop(&mut self) {
        if self.0.is_some() {
            if let Err(error) = self.signal(libc::SIGKILL) { eprintln!("Could not stop the delivery phase: {error}"); }
            if let Err(error) = self.reap() { eprintln!("Could not reap the delivery phase: {error}"); }
        }
    }
}

fn spawn(command: &mut Command, merged: bool, interrupted: &Interrupt) -> Result<(PhaseChild, UnixStream)> {
    // A shared stream preserves stdout/stderr interleaving as with 2>&1 | tee.
    let (input, output) = UnixStream::pair()?;
    input.set_nonblocking(true)?;
    let stderr = if merged { Stdio::from(OwnedFd::from(output.try_clone()?)) } else { Stdio::inherit() };
    interrupted.check()?;
    let child = command.stdin(Stdio::null())
        .stdout(Stdio::from(OwnedFd::from(output))).stderr(stderr).process_group(0).spawn();
    // Command retains configured descriptors so executing it again would work;
    // release those parent-side writers before waiting for stream EOF.
    command.stdout(Stdio::inherit()).stderr(Stdio::inherit());
    Ok((PhaseChild(Some(child?)), input))
}

fn pump_child(
    mut child: PhaseChild, mut input: UnixStream, interrupted: &Interrupt,
    mut consume: impl FnMut(&[u8], bool) -> io::Result<()>,
) -> Result<ExitStatus> {
    const QUIET_POLL: Duration = Duration::from_millis(25);
    const STOP_GRACE: Duration = Duration::from_secs(3);
    let mut bytes = [0_u8; 4096];
    let mut eof = false;
    let mut cancellation = None;
    let mut forced = false;
    loop {
        if cancellation.is_none() {
            if let Some(code) = interrupted.exit_code() {
                child.signal(code - 128)?;
                cancellation = Some(Instant::now());
            }
        }
        if !forced && cancellation.is_some_and(|start| start.elapsed() >= STOP_GRACE) {
            child.signal(libc::SIGKILL)?;
            forced = true;
        }
        if !eof {
            match input.read(&mut bytes) {
                Ok(0) => eof = true,
                Ok(count) => {
                    consume(&bytes[..count], cancellation.is_some())?;
                    // In the normal path a readable stream should be drained
                    // without delay. After escalation, check the leader even
                    // if an escaped descendant keeps writing to the stream.
                    if !forced { continue; }
                }
                Err(error) if matches!(error.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::Interrupted) => {}
                Err(error) => return Err(error.into()),
            }
        }
        if (eof || forced) && child.exited()? {
            if cancellation.is_some() && !forced {
                // The leader exited and the log is drained; retire any remaining
                // members of its group before releasing the reserved ID.
                child.signal(libc::SIGKILL)?;
            }
            let status = child.reap()?;
            interrupted.check()?;
            return Ok(status);
        }
        thread::sleep(QUIET_POLL);
    }
}

fn capture(command: &mut Command, merged: bool, interrupted: &Interrupt) -> Result<(ExitStatus, Vec<u8>)> {
    let (child, input) = spawn(command, merged, interrupted)?;
    let mut text = Vec::new();
    let status = pump_child(child, input, interrupted, |bytes, _| {
        text.extend_from_slice(bytes);
        Ok(())
    })?;
    Ok((status, text))
}

fn console_writable(interrupted: &Interrupt) -> io::Result<bool> {
    while interrupted.exit_code().is_none() {
        let mut descriptor = libc::pollfd { fd: libc::STDOUT_FILENO, events: libc::POLLOUT, revents: 0 };
        // SAFETY: the descriptor lives across the syscall and the array
        // contains exactly one initialized entry.
        let status = unsafe { libc::poll(&mut descriptor, 1, 25) };
        if status > 0 {
            if descriptor.revents & libc::POLLOUT != 0 {
                return Ok(interrupted.exit_code().is_none());
            }
            return Err(io::Error::new(io::ErrorKind::BrokenPipe, "Delivery progress stream closed"));
        }
        if status < 0 {
            let error = io::Error::last_os_error();
            if error.kind() != io::ErrorKind::Interrupted { return Err(error); }
        }
    }
    Ok(false)
}

struct Delivery<'a> {
    root: &'a Path,
    sdk: &'a Path,
    receipt: &'a Path,
    options: &'a [OsString],
    interrupted: &'a Interrupt,
    revision: String,
    phase: String,
}
impl Delivery<'_> {
    fn named(&mut self, phase: &str) { self.phase = phase.into(); }

    fn run_phase(&mut self, name: &str, heap: u16, inventory: &str, tasks: &[&str]) -> Result<()> {
        self.named(&format!("source-before-{name}"));
        self.interrupted.check()?;
        verify_source(self.root, &self.revision, self.interrupted)?;
        self.interrupted.check()?;
        self.named(name);

        let mut log = File::create(self.receipt.join(format!("{name}.log")))?;
        let mut report = OsString::from("-PemailNoticeReport=");
        report.push(self.receipt.join(inventory));
        let (child, input) = spawn(gradle(self.root, self.sdk).args(self.options)
            .arg(format!("-Dorg.gradle.jvmargs=-Xmx{heap}m -XX:ActiveProcessorCount=2 -Dfile.encoding=UTF-8"))
            .arg(report).args([":app:writeEmailRuntimeArtifactInventory", ":app:dependencyGuard"])
            .args(tasks), true, self.interrupted)?;
        let stdout = io::stdout();
        let mut stdout = stdout.lock();
        let status = pump_child(child, input, self.interrupted, |bytes, cancelled| {
            log.write_all(bytes)?;
            // Do not wait indefinitely for a slow progress consumer before
            // forwarding a PID-only signal to the actual build.
            if !cancelled && console_writable(self.interrupted)? {
                stdout.write_all(bytes)?;
                stdout.flush()?;
            }
            Ok(())
        })?;
        log.flush()?;
        if !status.success() { return Err(exit(status_code(status), format!("Gradle {name} failed ({status})"))); }
        phase_line(self.receipt, name, 0)
    }

    fn compare_inventory(&self, left: &str, right: &str) -> Result<()> {
        if fs::read(self.receipt.join(left))? != fs::read(self.receipt.join(right))? {
            return Err(format!("Delivery runtime inventories differ: {left} and {right}").into());
        }
        Ok(())
    }

    fn run(&mut self) -> Result<()> {
        self.revision = String::from_utf8(git(self.root, &["rev-parse", "HEAD"], self.interrupted)?)?;
        let tree = String::from_utf8(git(self.root, &["rev-parse", &format!("{}^{{tree}}", self.revision)], self.interrupted)?)?;
        fs::write(self.receipt.join("source"), format!("{} {tree}\n", self.revision))?;
        self.run_phase("resources", 2450, "resources-runtime.json",
            &[":app:processFossDeliveryResources", ":app:compileFossDeliveryKotlin", ":app:compileFossDeliveryJavaWithJavac"])?;
        self.run_phase("shrink", 2500, "shrink-runtime.json",
            &[":app:minifyFossDeliveryWithR8", ":app:l8DexDesugarLibFossDelivery", ":app:compileFossDeliveryArtProfile"])?;
        self.named("runtime-inventory");
        self.compare_inventory("resources-runtime.json", "shrink-runtime.json")?;
        self.named("shrink-mapping");
        const MAPPING: &str = "android/app/build/outputs/mapping/fossDelivery/mapping.txt";
        let mapping = self.root.join(MAPPING);
        let digest = sha256(&mapping)?;
        let mapping_receipt = self.receipt.join("r8-mapping.sha256");
        fs::write(&mapping_receipt, format!("{digest}  {MAPPING}\n"))?;
        self.run_phase("lint", 1800, "lint-runtime.json", &[":app:lintVitalFossDelivery"])?;
        self.named("verify-lint");
        self.compare_inventory("shrink-runtime.json", "lint-runtime.json")?;
        verify_mapping(&mapping_receipt, &mapping, MAPPING, &digest)?;
        self.run_phase("package", 1700, "runtime.json", &[":app:assembleFossDelivery"])?;
        self.named("runtime-inventory");
        self.compare_inventory("lint-runtime.json", "runtime.json")?;
        self.named("package-mapping");
        verify_mapping(&mapping_receipt, &mapping, MAPPING, &digest)?;
        self.named("final-source");
        verify_source(self.root, &self.revision, self.interrupted)?;
        self.named("complete");
        Ok(())
    }
}

fn sha256(path: &Path) -> Result<String> {
    let mut file = File::open(path)?;
    let mut sha = Sha256::new();
    let mut buffer = [0; 64 * 1024];
    loop {
        let count = file.read(&mut buffer)?;
        if count == 0 { return Ok(format!("{:x}", sha.finalize())); }
        sha.update(&buffer[..count]);
    }
}

fn verify_mapping(receipt: &Path, path: &Path, relative: &str, digest: &str) -> Result<()> {
    if fs::read(receipt)? != format!("{digest}  {relative}\n").as_bytes() {
        return Err("The recorded shrink mapping digest changed during delivery.".into());
    }
    if sha256(path)? != digest { return Err(format!("{relative}: FAILED").into()); }
    println!("{relative}: OK");
    Ok(())
}

fn delivery_option(arg: &OsStr) -> bool {
    let arg = arg.as_bytes();
    matches!(arg, b"--offline" | b"--no-build-cache" | b"--info" | b"--stacktrace" | b"-PdeliveryArm64=true")
        || ["-PmailPortableUiSource=", "-PmailNativeUiEngineSource=", "-PmailNativeDistribution=", "-PmailNativeNdkToolchain="]
            .iter().any(|prefix| arg.strip_prefix(prefix.as_bytes()).is_some_and(|path| !path.is_empty()))
}

pub fn run_os(args: &[OsString]) -> Result<()> {
    let interrupted = Interrupt::new()?;
    let java = java_path()?;
    let captured = capture(Command::new(&java).args(["-XshowSettings:properties", "-version"]), true, &interrupted);
    interrupted.check()?;
    let (status, settings) = captured.map_err(|_| "Unable to inspect the Java installation.")?;
    if !status.success() { return Err("Unable to inspect the Java installation.".into()); }
    let major = String::from_utf8_lossy(&settings).lines().find_map(|line| {
        let mut fields = line.split_ascii_whitespace();
        if fields.next()? == "java.specification.version" && fields.next()? == "=" {
            let version = fields.next()?;
            return version.bytes().all(|byte| byte.is_ascii_digit()).then(|| version.parse::<u32>().ok()).flatten();
        }
        None
    });
    if !major.is_some_and(|value| value >= 21) { return Err("Email requires Java 21 or newer.".into()); }
    let root = crate::repo_root().canonicalize()?;
    let sdk = sdk_path()?;
    if args.first().map(OsString::as_os_str) != Some(OsStr::new("--delivery")) {
        interrupted.check()?;
        return Err(gradle(&root, &sdk).arg(":app:assembleFossDebug").args(args).exec().into());
    }

    let mut options: Vec<OsString> = [
        "--no-daemon", "--max-workers=1", "--no-parallel", "--console=plain", "--no-configuration-cache",
        "-Dorg.gradle.unsafe.isolated-projects=false", "-Dorg.gradle.isolated-projects=false",
        "-Pkotlin.compiler.execution.strategy=in-process", "-PbuildOptimizedDelivery=true",
        "-I", "scripts/runtime-notices.init.gradle", "-PemailNoticeVariant=fossDelivery",
    ].into_iter().map(OsString::from).collect();
    let cache = root.join(".gradle");
    if cache.is_symlink() && cache.is_dir() {
        let mut option = OsString::from("--project-cache-dir=");
        option.push(cache.canonicalize()?);
        options.push(option);
    }
    for arg in &args[1..] {
        if !delivery_option(arg) { return Err(exit(2, format!("Unsupported delivery option: {}", arg.to_string_lossy()))); }
        options.push(arg.clone());
    }
    let receipts = root.join("build/reports/delivery");
    fs::create_dir_all(&receipts)?;
    let receipt = tempfile::Builder::new().prefix("run.").tempdir_in(receipts)?.keep();
    println!("Delivery build receipts: {}", receipt.display());
    let mut delivery = Delivery { root: &root, sdk: &sdk, receipt: &receipt, options: &options, interrupted: &interrupted,
        revision: String::new(), phase: "source".into() };
    let result = (|| -> Result<()> {
        let mut list = File::create(receipt.join("options"))?;
        for option in &options {
            list.write_all(option.as_bytes())?;
            list.write_all(b"\n")?;
        }
        interrupted.check()?;
        delivery.run()
    })();
    let result = interrupted.check().and(result);
    let status = result.as_ref().err().map(|error| error.downcast_ref::<Exit>().map_or(1, |exit| exit.code)).unwrap_or(0);
    let recorded = phase_line(&receipt, &delivery.phase, status);
    match (result, recorded) {
        (Err(error), Err(record_error)) => { eprintln!("Could not write delivery status: {record_error}"); Err(error) }
        (Err(error), _) => Err(error),
        (Ok(()), status) => status,
    }
}
