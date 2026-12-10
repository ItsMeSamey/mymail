//! Isolated Git fixtures for the negative-only release origin preflight.
use crate::{repo_root, Result};
use std::env;
use std::fs;
use std::path::Path;
use std::process::Command;

fn fixture_git(temp: &Path, repo: &Path, args: &[&str]) -> Result<String> {
    let path = env::var_os("PATH").ok_or("PATH must name the Git toolchain")?;
    let output = Command::new("git")
        .env_clear()
        .env("PATH", path)
        .env("HOME", temp)
        .env("GIT_CONFIG_NOSYSTEM", "1")
        .current_dir(repo)
        .args(args)
        .output()?;
    if !output.status.success() {
        return Err(format!("fixture git {} returned {}: {}", args.join(" "), output.status, String::from_utf8_lossy(&output.stderr)).into());
    }
    Ok(String::from_utf8(output.stdout)?.trim_end().to_owned())
}

fn commit(temp: &Path, repo: &Path) -> Result<String> {
    fixture_git(temp, repo, &["add", "-A"])?;
    fixture_git(temp, repo, &[
        "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
        "-c", "commit.gpgSign=false", "commit", "-qm", "fixture",
    ])?;
    fixture_git(temp, repo, &["rev-parse", "HEAD"])
}

fn check(tool: &Path, repo: &Path, temp: &Path, want: i32, message: &str, rev: &str, witness: Option<&Path>, poisoned: bool) -> Result<()> {
    let mut command = Command::new(tool);
    command.current_dir(repo).arg(repo).arg(rev);
    if let Some(path) = witness {
        command.arg(path);
    }
    if poisoned {
        command.env("GIT_DIR", temp.join("nonexistent"));
    }
    let output = command.output()?;
    let mut log = output.stdout;
    log.extend(output.stderr);
    let log = String::from_utf8_lossy(&log);
    if output.status.code() != Some(want) || !log.contains(message) {
        return Err(format!(
            "origin tool for {rev} returned {}, expected exit {want} and {message:?}:\n{log}",
            output.status
        ).into());
    }
    Ok(())
}

pub fn run(args: &[String]) -> Result<()> {
    if !args.is_empty() {
        return Err("usage: mail-tools check-source-origin".into());
    }
    let temp = tempfile::tempdir()?;
    let temp = temp.path();
    let tool = temp.join(format!("tool{}", env::consts::EXE_SUFFIX));
    let source = repo_root().join("scripts/mail-source-origin.rs");
    let status = Command::new("rustc")
        .arg("--edition=2021")
        .arg(source)
        .arg("-o")
        .arg(&tool)
        .status()?;
    if !status.success() {
        return Err(format!("Could not compile the origin preflight fixture tool: {status}").into());
    }
    let repo = temp.join("repo");
    fixture_git(temp, temp, &["init", "-q", "--template=", "repo"])?;
    fs::create_dir(repo.join("tests"))?;
    fs::create_dir(repo.join("tooling"))?;
    fs::write(repo.join("main.rs"), "fn main() {}\n")?;
    for path in ["tooling/Kotlin Recipes.txt", "tests/model.java.txt"] {
        fs::write(repo.join(path), b"")?;
    }
    let clean = commit(temp, &repo)?;
    let managed = ["tests/a.kt", "tooling/build.kts", "tooling/line\nbreak.JAVA"];
    for path in managed {
        fs::write(repo.join(path), b"")?;
    }
    let dirty = commit(temp, &repo)?;
    for path in managed {
        fs::remove_file(repo.join(path))?;
    }

    let verify = |want, message: &str, rev: &str, witness: Option<&Path>| {
        check(&tool, &repo, temp, want, message, rev, witness, false)
    };
    verify(1, "3 tracked managed-source paths", &dirty, None)?;
    verify(2, "release origin not proven", &clean, None)?;
    let witness = temp.join("w");
    fs::write(&witness, format!("mail-managed-inputs-v1\t{clean}\nkotlin\tgenerated/pretend.rs\n"))?;
    verify(1, "witness reports kotlin input", &clean, Some(&witness))?;
    verify(1, "tracked blocker remains", &dirty, Some(&witness))?;
    fs::write(&witness, format!("mail-managed-inputs-v1\t{clean}\n"))?;
    verify(2, "empty witness", &clean, Some(&witness))?;
    verify(2, "expected full commit", "HEAD", None)?;
    let tree = fixture_git(temp, &repo, &["rev-parse", &format!("{clean}^{{tree}}")])?;
    verify(2, "git:", &tree, None)?;
    fs::write(&witness, format!("mail-managed-inputs-v1\t{dirty}\njava\tgenerated.ok\n"))?;
    verify(2, "wrong witness version or commit", &clean, Some(&witness))?;
    fs::write(&witness, format!("mail-managed-inputs-v1\t{clean}\njava\tgenerated.ok\nrust\tbad\n"))?;
    verify(2, "invalid managed-input witness", &clean, Some(&witness))?;
    fixture_git(temp, &repo, &["replace", &dirty, &clean])?;
    check(&tool, &repo, temp, 1, "3 tracked managed-source paths", &dirty, None, true)?;
    Ok(())
}
