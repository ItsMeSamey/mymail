//! Resolve the exact portable UI checkout registered for this Mail revision.

use crate::{runtime_dir, Result};
use serde::Deserialize;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

#[derive(Deserialize)]
struct Pin {
    commit: String,
    repository: String,
}

fn git_command(checkout: &Path) -> Command {
    let mut command = Command::new("git");
    command.arg("-C").arg(checkout);
    command
}

fn git(checkout: &Path, args: &[&str]) -> Result<String> {
    let output = git_command(checkout)
        .args(args)
        .stderr(Stdio::inherit())
        .output()?;
    if !output.status.success() {
        return Err(format!(
            "git {} in {} failed ({})",
            args.join(" "),
            checkout.display(),
            output.status
        )
        .into());
    }
    Ok(String::from_utf8(output.stdout)?.trim().to_owned())
}

pub fn verified(checkout: PathBuf, commit: &str) -> Result<PathBuf> {
    if !checkout.is_dir() || git(&checkout, &["rev-parse", "HEAD"])? != commit {
        return Err(format!("Portable UI checkout {} must be at {commit}", checkout.display()).into());
    }
    if !git(&checkout, &["status", "--porcelain", "--untracked-files=normal"])?.is_empty() {
        return Err(format!("Portable UI checkout has local changes: {}", checkout.display()).into());
    }
    Ok(checkout)
}

pub fn resolve(override_path: Option<&Path>, offline: bool, pin_file: &str) -> Result<PathBuf> {
    let Pin { commit, repository } =
        serde_json::from_slice(&fs::read(runtime_dir().join(pin_file))?)?;
    if commit.len() != 40
        || !commit
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err("The registered portable UI source must name an exact Git commit".into());
    }

    if let Some(path) = override_path {
        let absolute = std::path::absolute(path)?;
        return verified(fs::canonicalize(&absolute).unwrap_or(absolute), &commit);
    }

    let cache_home = match env::var_os("XDG_CACHE_HOME") {
        Some(home) => PathBuf::from(home),
        None => env::home_dir()
            .ok_or("Could not determine the home directory for the portable UI cache")?
            .join(".cache"),
    };
    let name = repository.rsplit('/').next().unwrap_or_default();
    let cache = cache_home
        .join("smallthingz")
        .join(name.strip_suffix(".git").unwrap_or(name));
    let checkout = cache.join(&commit);
    if checkout.exists() {
        return verified(checkout, &commit);
    }
    if offline {
        return Err(format!(
            "Portable UI {commit} is missing from {}. Supply its checkout with --ui-source.",
            cache.display()
        )
        .into());
    }

    fs::create_dir_all(&cache)?;
    let temporary = tempfile::Builder::new()
        .prefix(".fetch-")
        .tempdir_in(&cache)?;
    let staged = temporary.path().join("source");
    fs::create_dir(&staged)?;
    git(&staged, &["init", "--quiet"])?;
    git(&staged, &["remote", "add", "origin", &repository])?;
    let status = git_command(&staged)
        .args(["fetch", "--quiet", "--no-tags", "--depth=1", "origin", &commit])
        .env("GIT_TERMINAL_PROMPT", "0")
        .status()?;
    if !status.success() {
        return Err(format!(
            "Could not fetch {repository} at {commit}. Configure Git access or supply --ui-source."
        )
        .into());
    }
    git(&staged, &["checkout", "--quiet", "--detach", "FETCH_HEAD"])?;
    let staged = verified(staged, &commit)?;
    if let Err(error) = fs::rename(staged, &checkout) {
        if !checkout.is_dir() {
            return Err(error.into());
        }
    }
    temporary.close()?;
    verified(checkout, &commit)
}
