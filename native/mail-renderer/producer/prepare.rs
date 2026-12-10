//! Install the pinned Stylo crate and Mail's patch for ordinary Cargo commands.
use std::env;
use std::error::Error;
use std::fs::{self, OpenOptions};
use std::io;
use std::os::unix::fs::symlink;
use std::path::{Path, PathBuf};
use std::process::Command;

use crate::{digest_file, run, tree_digest, TempDir};

#[path = "blitz.rs"]
pub(crate) mod blitz;

const CRATE: &str = "stylo-0.24.0.crate";
const URL: &str = "https://static.crates.io/crates/stylo/stylo-0.24.0.crate";
const PIN: &str = include_str!("../vendor/stylo.sha256");

fn cached_archive() -> io::Result<Option<PathBuf>> {
    let Some(cargo_home) = env::var_os("CARGO_HOME")
        .map(PathBuf::from)
        .or_else(|| env::home_dir().map(|home| home.join(".cargo")))
    else {
        return Ok(None);
    };
    let entries = match fs::read_dir(cargo_home.join("registry/cache")) {
        Ok(entries) => entries,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(error),
    };
    let mut archives = Vec::new();
    for entry in entries {
        let candidate = entry?.path().join(CRATE);
        if candidate.is_file() {
            archives.push(candidate);
        }
    }
    archives.sort_unstable();
    Ok(archives.into_iter().next())
}

pub(crate) fn prepare(
    root: &Path,
    archive: Option<&Path>,
    offline: bool,
) -> Result<(), Box<dyn Error>> {
    let from_env = env::var_os("MAIL_STYLO_CRATE")
        .filter(|value| !value.is_empty())
        .map(PathBuf::from);
    prepare_locked(root, |root, generated| {
        blitz::prepare(root, generated, offline)?;
        prepare_stylo(root, generated, archive.or(from_env.as_deref()), offline, PIN.trim())
    })
}

#[cfg(test)]
pub(crate) fn prepare_pinned(
    root: &Path,
    archive: Option<&Path>,
    offline: bool,
    expected: &str,
) -> Result<(), Box<dyn Error>> {
    prepare_locked(root, |root, generated| {
        prepare_stylo(root, generated, archive, offline, expected)
    })
}

fn prepare_locked(
    root: &Path,
    prepare: impl FnOnce(&Path, &Path) -> Result<(), Box<dyn Error>>,
) -> Result<(), Box<dyn Error>> {
    let root = root.canonicalize()?;
    let generated = root.join("third_party");
    fs::create_dir_all(&generated)?;
    let lock = OpenOptions::new()
        .create(true)
        .append(true)
        .open(generated.join(".stylo.lock"))?;
    lock.lock()?;
    prepare(&root, &generated)
}

fn prepare_stylo(
    root: &Path,
    generated: &Path,
    archive: Option<&Path>,
    offline: bool,
    expected: &str,
) -> Result<(), Box<dyn Error>> {
    let vendor = root.join("vendor");
    let mut recipes = fs::read_dir(&vendor)?
        .map(|entry| entry.map(|entry| entry.path()))
        .collect::<io::Result<Vec<_>>>()?;
    recipes.push(root.join("producer/prepare.rs"));
    recipes.sort_unstable();
    let recipe = tree_digest(root, recipes)?;

    let destination_name = format!("stylo-{recipe}");
    let destination = generated.join(&destination_name);
    let link = generated.join("stylo");
    if !destination.try_exists()? {
        let work = TempDir::new(generated)?;
        let snapshot = work.path().join(CRATE);
        let cached = if archive.is_none() {
            cached_archive()?
        } else {
            None
        };
        if let Some(source) = archive.or(cached.as_deref()) {
            fs::copy(source, &snapshot)?;
        } else if offline {
            return Err(format!("Offline build requires MAIL_STYLO_CRATE or cached {CRATE}").into());
        } else {
            run(Command::new("curl")
                .args(["--disable", "--fail", "--silent", "--show-error", "--location"])
                .arg("--output")
                .arg(&snapshot)
                .arg(URL))?;
        }
        // Hash exactly the private copy which will be extracted, not a cache
        // entry that might be replaced between verification and extraction.
        if digest_file(&snapshot)? != expected {
            return Err("Incorrect Stylo 0.24.0 crate SHA-256".into());
        }
        run(Command::new("tar")
            .env_remove("TAR_OPTIONS")
            .arg("-xf")
            .arg(&snapshot)
            .current_dir(work.path()))?;
        let tree = work.path().join("stylo-0.24.0");
        run(Command::new("patch")
            .args(["--batch", "--silent", "--fuzz=0", "-p1", "-i"])
            .arg(vendor.join("stylo.patch"))
            .current_dir(&tree))?;
        for name in ["LICENSE-MPL-2.0", "MAIL-FORK.md"] {
            fs::copy(vendor.join(name), tree.join(name))?;
        }
        fs::rename(tree, destination)?;
    }

    let target = Path::new(&destination_name);
    if fs::read_link(&link).is_ok_and(|current| current.as_path() == target) {
        return Ok(());
    }
    let work = TempDir::new(generated)?;
    let replacement = work.path().join("stylo");
    symlink(target, &replacement)?;
    fs::rename(replacement, link)?;
    Ok(())
}
