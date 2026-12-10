//! Copy exported EML files; deletion is opt-in and requires exact filenames.
use crate::{Result, device_util::{Interrupt, adb, exit, status_code}};
use sha2::{Digest, Sha256};
use std::{ffi::{OsStr, OsString}, fs, io::Read, os::unix::{ffi::{OsStrExt, OsStringExt}, fs::{DirBuilderExt, PermissionsExt}},
    path::{Path, PathBuf}, process::Stdio};

const USAGE: &str = "Usage: mail-tools extract-eml --serial SERIAL [--output DIRECTORY] [--delete] [--] [NAME.eml ...]";
const DOWNLOADS: &[u8] = b"/sdcard/Download/";

fn remote_path(name: &OsStr) -> OsString {
    OsString::from_vec([DOWNLOADS, name.as_bytes()].concat())
}

fn quote(value: &OsStr) -> Vec<u8> {
    let mut quoted = vec![b'\''];
    for byte in value.as_bytes() {
        if *byte == b'\'' { quoted.extend_from_slice(b"'\\''"); }
        else { quoted.push(*byte); }
    }
    quoted.push(b'\'');
    quoted
}

fn command(parts: &[&[u8]]) -> OsString {
    OsString::from_vec(parts.concat())
}

fn hash(path: &Path) -> Result<String> {
    let mut file = fs::File::open(path)?;
    let mut sha = Sha256::new();
    let mut bytes = [0u8; 64 * 1024];
    loop {
        let count = file.read(&mut bytes)?;
        if count == 0 { return Ok(format!("{:x}", sha.finalize())); }
        sha.update(&bytes[..count]);
    }
}

pub fn run_os(args: &[OsString]) -> Result<()> {
    let (mut serial, mut output, mut delete) = (OsStr::new(""), OsStr::new("./eml-files"), false);
    let mut pos = 0;
    let usage = || exit(2, USAGE);
    while let Some(option) = args.get(pos).map(OsString::as_os_str) {
        match option.as_bytes() {
            b"--serial" | b"--output" => {
                let value = args.get(pos + 1).ok_or_else(usage)?.as_os_str();
                if option == "--serial" { serial = value; } else { output = value; }
                pos += 2;
            }
            b"--delete" => { delete = true; pos += 1; }
            b"-k" | b"--keep" => { delete = false; pos += 1; }
            b"-h" | b"--help" => { println!("{USAGE}"); return Ok(()); }
            b"--" => { pos += 1; break; }
            option if option.starts_with(b"-") => return Err(usage()),
            _ => break,
        }
    }
    let mut names = args[pos..].to_vec();
    if serial.is_empty() || (delete && names.is_empty()) { return Err(usage()); }
    let signal = Interrupt::new()?;
    let output = PathBuf::from(output);
    fs::DirBuilder::new().recursive(true).mode(0o700).create(&output)?;
    let scratch = tempfile::Builder::new().prefix(".eml-copy.").tempdir_in(&output)?;
    if names.is_empty() {
        signal.check()?;
        let listed = adb(serial).args(["exec-out", "find '/sdcard/Download' -maxdepth 1 -type f -name '*.eml' -print0"])
            .stderr(Stdio::inherit()).output();
        signal.check()?;
        let listed = listed?;
        if !listed.status.success() {
            return Err(exit(status_code(listed.status), format!("Could not list exported EML files ({})", listed.status)));
        }
        if !listed.stdout.is_empty() {
            let paths = listed.stdout.strip_suffix(&[0]).unwrap_or(&listed.stdout);
            for path in paths.split(|byte| *byte == 0) {
                let Some(name) = path.strip_prefix(DOWNLOADS) else { return Err("Unexpected path returned from Downloads.".into()); };
                names.push(OsString::from_vec(name.to_vec()));
            }
        }
    }
    for name in &names {
        let name = name.as_bytes();
        if !name.ends_with(b".eml") || name == b".eml" || name.contains(&b'/') || name.contains(&0) {
            return Err(exit(2, "Expected an exported EML filename without a directory."));
        }
    }

    let target = scratch.path().join("file");
    let (mut copied, mut deleted, mut failed) = (0, 0, false);
    for name in names {
        signal.check()?;
        let local = output.join(&name);
        let display = name.to_string_lossy();
        let exists = match fs::symlink_metadata(&local) {
            Ok(_) => true,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => false,
            Err(error) => return Err(error.into()),
        };
        if exists {
            eprintln!("Skipping existing output: {}", local.display());
            failed = true;
            continue;
        }
        let remote = remote_path(&name);
        let quoted = quote(&remote);
        let test = command(&[b"test -f ", &quoted, b" && test ! -L ", &quoted]);
        let copy = (|| -> Result<()> {
            let status = adb(serial).arg("shell").arg(test).status();
            signal.check()?;
            if !status?.success() { return Err("Not a regular, non-symlink file".into()); }
            let status = adb(serial).arg("pull").arg(&remote).arg(&target).stdout(Stdio::null()).status();
            signal.check()?;
            if !status?.success() { return Err("adb pull failed".into()); }
            fs::set_permissions(&target, fs::Permissions::from_mode(0o600))?;
            fs::hard_link(&target, &local)?;
            Ok(())
        })();
        if let Err(error) = copy {
            signal.check()?;
            eprintln!("Could not copy {display}: {error}.");
            match fs::remove_file(&target) {
                Ok(()) => {}
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                Err(error) => return Err(error.into()),
            }
            failed = true;
            continue;
        }
        fs::remove_file(&target)?;
        copied += 1;
        if delete {
            signal.check()?;
            let hash = hash(&local)?;
            let remove = command(&[b"test -f ", &quoted, b" && test ! -L ", &quoted,
                b" && sum=$(sha256sum < ", &quoted, b") && test \"${sum%% *}\" = '",
                hash.as_bytes(), b"' && rm -- ", &quoted]);
            let status = adb(serial).arg("shell").arg(remove).status();
            signal.check()?;
            if status.is_ok_and(|status| status.success()) { deleted += 1; }
            else {
                eprintln!("Source changed or could not be removed: {display}");
                failed = true;
            }
        }
    }
    println!("Copied {copied} file(s), removed {deleted} source file(s).");
    if failed { return Err(exit(1, "")); }
    Ok(())
}
