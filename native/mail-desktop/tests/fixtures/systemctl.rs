//! Private fake user manager for the service-settings fixture. This module
//! never resolves or invokes a systemctl binary or other subprocess.

use std::{
    env,
    ffi::{OsStr, OsString},
    fs::{self, OpenOptions},
    io::{self, Write},
    os::unix::ffi::OsStrExt,
    path::{Path, PathBuf},
    thread,
    time::Duration,
};

const FLAGS: [&str; 3] = ["--user", "--no-pager", "--no-ask-password"];

pub(crate) fn run(args: &[OsString]) -> crate::Result<u8> {
    let Some(manager) = private_manager() else {
        return Ok(2);
    };
    let Some(command) = args.get(3..) else {
        return Ok(2);
    };
    if !args[..3]
        .iter()
        .zip(FLAGS)
        .all(|(arg, flag)| arg.as_os_str() == OsStr::new(flag))
    {
        return Ok(1);
    }

    let mut line = Vec::new();
    for (index, arg) in command.iter().enumerate() {
        if index != 0 {
            line.push(b' ');
        }
        line.extend_from_slice(arg.as_os_str().as_bytes());
    }

    let mut record = line.clone();
    record.push(b'\n');
    if open_state(&manager.join("commands"), true)
        .and_then(|mut file| file.write_all(&record))
        .is_err()
    {
        return Ok(2);
    }

    Ok(match line.as_slice() {
        b"show --property=LoadState,UnitFileState,ActiveState app.smallthings.email.service" => {
            let enabled = if manager.join("enabled").is_file() { "enabled" } else { "disabled" };
            let active = if manager.join("running").is_file() { "active" } else { "inactive" };
            let hold = manager.join("hold-show");
            if hold.is_file() {
                if touch(&manager, "sampled-show").is_err() {
                    return Ok(2);
                }
                while hold.is_file() {
                    thread::sleep(Duration::from_millis(25));
                }
            }
            let result = writeln!(
                io::stdout().lock(),
                "LoadState=loaded\nUnitFileState={enabled}\nActiveState={active}"
            );
            if result.is_ok() { 0 } else { 2 }
        }
        b"daemon-reload" => 0,
        b"enable app.smallthings.email.service" => if touch(&manager, "enabled").is_ok() { 0 } else { 2 },
        b"start app.smallthings.email.service" => {
            if touch(&manager, "running").is_err() {
                return Ok(2);
            }
            let fail = manager.join("fail-start");
            if fail.is_file() {
                // A partial start becomes active before reporting failure, once.
                let _ = fs::remove_file(fail);
                1
            } else {
                0
            }
        }
        b"stop app.smallthings.email.service" => u8::from(remove(&manager, "running").is_err()),
        b"disable app.smallthings.email.service" => u8::from(remove(&manager, "enabled").is_err()),
        b"disable --now app.smallthings.email.service" => {
            let enabled = remove(&manager, "enabled");
            let running = remove(&manager, "running");
            u8::from(enabled.is_err() || running.is_err())
        }
        _ => 2,
    })
}

fn private_manager() -> Option<PathBuf> {
    let home = PathBuf::from(env::var_os("HOME")?);
    let manager = PathBuf::from(env::var_os("MAIL_TEST_MANAGER")?);
    if !home.is_absolute()
        || PathBuf::from(env::var_os("MAIL_SERVICE_TEST_HOME")?) != home
        || PathBuf::from(env::var_os("XDG_CONFIG_HOME")?) != home.join("config")
        || manager != home.join("bin")
        || env::var_os("PATH")?.as_os_str() != manager.as_os_str()
        || !manager.is_dir()
        || manager.canonicalize().ok()? != home.canonicalize().ok()?.join("bin")
    {
        return None;
    }
    Some(manager)
}

fn open_state(path: &Path, append: bool) -> io::Result<fs::File> {
    // Fixture state must be a regular file under the isolated manager, not a
    // symlink to user data or a FIFO/device.
    match path.symlink_metadata() {
        Ok(metadata) if !metadata.file_type().is_file() => {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "invalid manager state file"));
        }
        Ok(_) => {}
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error),
    }
    OpenOptions::new()
        .create(true)
        .write(true)
        .append(append)
        .truncate(!append)
        .open(path)
}

fn touch(manager: &Path, name: &str) -> io::Result<()> {
    open_state(&manager.join(name), false).map(drop)
}

fn remove(manager: &Path, name: &str) -> io::Result<()> {
    match fs::remove_file(manager.join(name)) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        result => result,
    }
}
