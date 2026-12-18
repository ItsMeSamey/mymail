// SPDX-License-Identifier: MIT OR Apache-2.0

mod android;
mod prepare;
#[cfg(test)]
mod prepare_tests;
#[cfg(test)]
mod blitz_tests;

use std::{
    collections::BTreeMap,
    env,
    error::Error,
    ffi::{OsStr, OsString},
    fs::{self, File},
    io::{self, Write},
    os::unix::{ffi::OsStrExt, fs::DirBuilderExt},
    path::{Path, PathBuf},
    process::{Command, ExitCode, Stdio},
    sync::atomic::{AtomicU64, Ordering},
    time::{SystemTime, UNIX_EPOCH},
};

type Result<T> = std::result::Result<T, Box<dyn Error>>;

const HELP: &str = "Usage:
  mail-renderer-producer prepare [--root PATH] [--crate PATH] [--offline]
  mail-renderer-producer build [--root PATH] --out PATH [--prebuilt PATH]
    [--from-source] [--serial-scratch] [--offline] [--ndk PATH]
    [--android-jar PATH] [--jsoup PATH] [--stylo-crate PATH]

--root defaults to the current directory. Environment: MAIL_STYLO_CRATE, MAIL_BLITZ_SOURCE,
ANDROID_NDK_HOME, ANDROID_JAR, JSOUP_JAR, ANDROID_HOME or ANDROID_SDK_ROOT.";

#[derive(Default)]
struct Args {
    root: Option<PathBuf>,
    out: Option<PathBuf>,
    prebuilt: Option<PathBuf>,
    from_source: bool,
    serial_scratch: bool,
    offline: bool,
    ndk: Option<PathBuf>,
    android_jar: Option<PathBuf>,
    jsoup: Option<PathBuf>,
    stylo_crate: Option<PathBuf>,
}

#[derive(Clone, Copy)]
enum Action {
    Prepare,
    Build,
}

fn env_path(name: &str) -> Option<PathBuf> {
    env::var_os(name).filter(|value| !value.is_empty()).map(PathBuf::from)
}

fn parse_args(mut argv: impl Iterator<Item = OsString>) -> Result<Option<(Action, Args)>> {
    let action = match argv.next().as_deref().and_then(OsStr::to_str) {
        Some("prepare") => Action::Prepare,
        Some("build") => Action::Build,
        Some("-h" | "--help") => return Ok(None),
        _ => return Err("Expected a prepare or build subcommand (see --help)".into()),
    };
    let mut args = Args::default();
    while let Some(argument) = argv.next() {
        let raw = argument.as_bytes();
        let (option, value) = match raw.iter().position(|&byte| byte == b'=') {
            Some(i) => (&raw[..i], Some(OsStr::from_bytes(&raw[i + 1..]))),
            None => (raw, None),
        };
        let build = matches!(action, Action::Build);
        let field = match option {
            b"--root" => &mut args.root,
            b"--crate" if !build => &mut args.stylo_crate,
            b"--stylo-crate" if build => &mut args.stylo_crate,
            b"--out" if build => &mut args.out,
            b"--prebuilt" if build => &mut args.prebuilt,
            b"--ndk" if build => &mut args.ndk,
            b"--android-jar" if build => &mut args.android_jar,
            b"--jsoup" if build => &mut args.jsoup,
            b"-h" | b"--help" if value.is_none() => return Ok(None),
            b"--offline" if value.is_none() => {
                args.offline = true;
                continue;
            }
            b"--from-source" if build && value.is_none() => {
                args.from_source = true;
                continue;
            }
            b"--serial-scratch" if build && value.is_none() => {
                args.serial_scratch = true;
                continue;
            }
            _ => return Err(format!("Unexpected argument: {}", argument.to_string_lossy()).into()),
        };
        let path = match value {
            Some(value) => Some(value.to_owned()),
            None => argv.next().filter(|arg| !arg.as_bytes().starts_with(b"-")),
        }
        .filter(|path| !path.is_empty())
        .ok_or_else(|| format!("Missing path for {}", String::from_utf8_lossy(option)))?;
        *field = Some(PathBuf::from(path));
    }
    if matches!(action, Action::Build) {
        if args.out.is_none() {
            return Err("--out is required".into());
        }
        let sdk = env_path("ANDROID_HOME").or_else(|| env_path("ANDROID_SDK_ROOT"));
        args.ndk = args.ndk.or_else(|| env_path("ANDROID_NDK_HOME"))
            .or_else(|| sdk.as_ref().map(|path| path.join("ndk/27.3.13750724")));
        args.android_jar = args.android_jar.or_else(|| env_path("ANDROID_JAR"))
            .or_else(|| sdk.as_ref().map(|path| path.join("platforms/android-37.0/android.jar")));
        args.jsoup = args.jsoup.or_else(|| env_path("JSOUP_JAR"));
    }
    Ok(Some((action, args)))
}

fn execute() -> Result<()> {
    let Some((action, args)) = parse_args(env::args_os().skip(1))? else {
        println!("{HELP}");
        return Ok(());
    };
    let root = args.root.as_deref().unwrap_or_else(|| Path::new("."));
    let root = root.canonicalize()
        .map_err(|error| format!("Renderer root {}: {error}", root.display()))?;
    match action {
        Action::Prepare => prepare::prepare(&root, args.stylo_crate.as_deref(), args.offline),
        Action::Build => android::build(&root, &args),
    }
}

fn main() -> ExitCode {
    match execute() {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("mail-renderer-producer: {error}");
            ExitCode::FAILURE
        }
    }
}

fn run(command: &mut Command) -> Result<()> {
    let status = command.status().map_err(|error| {
        format!("{}: {error}", command.get_program().to_string_lossy())
    })?;
    if !status.success() {
        return Err(format!("{}: {status}", command.get_program().to_string_lossy()).into());
    }
    Ok(())
}

struct TempDir(PathBuf);

impl TempDir {
    fn new(parent: &Path) -> io::Result<Self> {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_nanos();
        let mut builder = fs::DirBuilder::new();
        builder.mode(0o700);
        for _ in 0..128 {
            let serial = NEXT.fetch_add(1, Ordering::Relaxed);
            let path = parent.join(format!(".mail-renderer-{}-{now:x}-{serial:x}", std::process::id()));
            match builder.create(&path) {
                Ok(()) => return Ok(Self(path)),
                Err(error) if error.kind() == io::ErrorKind::AlreadyExists => continue,
                Err(error) => return Err(error),
            }
        }
        Err(io::Error::new(io::ErrorKind::AlreadyExists, "No private temporary directory name available"))
    }

    fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        if let Err(error) = fs::remove_dir_all(&self.0) {
            if error.kind() != io::ErrorKind::NotFound {
                eprintln!("Could not clean up {}: {error}", self.0.display());
            }
        }
    }
}

fn files(directory: &Path) -> io::Result<Vec<PathBuf>> {
    fn walk(directory: &Path, paths: &mut Vec<PathBuf>) -> io::Result<()> {
        for entry in fs::read_dir(directory)? {
            let entry = entry?;
            let kind = entry.file_type()?;
            let path = entry.path();
            if kind.is_dir() {
                walk(&path, paths)?;
            } else if kind.is_file() || (kind.is_symlink() && path.is_file()) {
                paths.push(path);
            }
        }
        Ok(())
    }

    let mut paths = Vec::new();
    walk(directory, &mut paths)?;
    Ok(paths)
}

fn openssl() -> Command {
    let mut command = Command::new("openssl");
    command.args(["dgst", "-sha256", "-binary"]);
    command
}

fn checked_digest(output: std::process::Output) -> Result<[u8; 32]> {
    if !output.status.success() {
        return Err(format!(
            "openssl: {}: {}", output.status, String::from_utf8_lossy(&output.stderr).trim()
        ).into());
    }
    output.stdout.try_into().map_err(|_| "openssl: expected a 32-byte SHA-256 digest".into())
}

fn raw_file_digest(path: &Path) -> Result<[u8; 32]> {
    let file = File::open(path).map_err(|error| format!("{}: {error}", path.display()))?;
    checked_digest(openssl().stdin(file).output().map_err(|error| format!("openssl: {error}"))?)
}

fn hex(bytes: [u8; 32]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut result = String::with_capacity(64);
    for byte in bytes {
        result.push(DIGITS[usize::from(byte >> 4)] as char);
        result.push(DIGITS[usize::from(byte & 15)] as char);
    }
    result
}

fn digest_file(path: &Path) -> Result<String> {
    Ok(hex(raw_file_digest(path)?))
}

fn tree_digest(root: &Path, inputs: Vec<PathBuf>) -> Result<String> {
    let mut files = inputs.iter().map(|path| {
        let relative = path.strip_prefix(root)?;
        let name = relative.to_str()
            .ok_or_else(|| format!("Non-UTF-8 renderer input: {}", path.display()))?;
        Ok((name.as_bytes(), path))
    }).collect::<Result<Vec<_>>>()?;
    files.sort_unstable_by(|(a, _), (b, _)| a.cmp(b));
    let mut bytes = Vec::new();
    for (name, path) in files {
        bytes.extend_from_slice(name);
        bytes.push(0);
        bytes.extend_from_slice(&raw_file_digest(path)?);
    }
    let mut child = openssl()
        .stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::inherit())
        .spawn().map_err(|error| format!("openssl: {error}"))?;
    let written = child.stdin.take().expect("piped OpenSSL input").write_all(&bytes);
    let output = child.wait_with_output()?;
    let digest = checked_digest(output)?;
    written?;
    Ok(hex(digest))
}

fn pin(name: &str) -> Result<&'static str> {
    const NAMES: [&str; 4] = ["sources", "aar", "android28", "jsoup"];

    fn trim(text: &str) -> &str {
        text.trim_start_matches([' ', '\n', '\r', '\t'])
    }

    fn quoted(text: &str) -> Option<(&str, &str)> {
        trim(text).strip_prefix('"')?.split_once('"')
    }

    // This manifest's schema permits only the four literal keys and lowercase
    // SHA-256 strings, so escapes, nested values and repeats are all invalid.
    let invalid = "Invalid renderer qualified.json";
    let mut rest = trim(include_str!("../qualified.json")).strip_prefix('{').ok_or(invalid)?;
    let mut pins = BTreeMap::new();
    loop {
        let (key, tail) = quoted(rest).ok_or(invalid)?;
        let tail = trim(tail).strip_prefix(':').ok_or(invalid)?;
        let (value, tail) = quoted(tail).ok_or(invalid)?;
        if !NAMES.contains(&key)
            || value.len() != 64
            || !value.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            || pins.insert(key, value).is_some()
        {
            return Err(invalid.into());
        }
        match trim(tail).as_bytes().first() {
            Some(b',') => rest = &trim(tail)[1..],
            Some(b'}') if trim(&trim(tail)[1..]).is_empty() => break,
            _ => return Err(invalid.into()),
        }
    }
    if pins.len() != NAMES.len() {
        return Err("Missing required renderer qualified.json pins".into());
    }
    pins.get(name).copied().ok_or_else(|| format!("Unknown renderer pin: {name}").into())
}
