//! CI validators and external tool adapters.
use crate::{Exit, Result};
use regex::Regex;
use serde_json::Value;
use std::{
    env, fs,
    path::{Path, PathBuf},
    os::unix::process::ExitStatusExt,
    process::{Command, ExitStatus, Stdio},
};

fn command_failure(status: ExitStatus) -> Box<dyn std::error::Error> {
    Exit { code: status.code().unwrap_or_else(|| 128 + status.signal().unwrap_or(1)), message: String::new() }.into()
}

fn fail_stdout(message: impl std::fmt::Display) -> Box<dyn std::error::Error> {
    println!("{message}");
    Exit { code: 1, message: String::new() }.into()
}

fn output_json(command: &mut Command) -> Result<Value> {
    let output = command.stderr(Stdio::inherit()).output()?;
    if !output.status.success() {
        return Err(command_failure(output.status));
    }
    Ok(serde_json::from_slice(&output.stdout)?)
}

fn checked(command: &mut Command) -> Result<()> {
    let status = command.status()?;
    if !status.success() {
        return Err(command_failure(status));
    }
    Ok(())
}

pub fn manage_comment(args: &[String]) -> Result<()> {
    let [pr, identifier, message, status, rest @ ..] = args else {
        return Err(fail_stdout("Usage: manage-pr-comment <pr-number> <identifier> <message> <status> [resolved-message]"));
    };
    if rest.len() > 1 {
        return Err(fail_stdout("Usage: manage-pr-comment <pr-number> <identifier> <message> <status> [resolved-message]"));
    }
    let listing = format!("repos/{{owner}}/{{repo}}/issues/{pr}/comments");
    let comments = output_json(Command::new("gh").args(["api", &listing]))?;
    let comments = comments.as_array().ok_or("Expected GitHub issue comments array")?;
    let found = comments.iter()
        .find(|entry| entry["body"].as_str().is_some_and(|body| body.contains(identifier.as_str())))
        .and_then(|entry| entry["id"].as_u64());
    let (method, endpoint, body) = match (status.as_str(), found) {
        ("invalid", Some(id)) => {
            println!("Updating existing comment {id}");
            ("PATCH", format!("repos/{{owner}}/{{repo}}/issues/comments/{id}"), message.as_str())
        }
        ("invalid", None) => {
            println!("Creating new comment");
            ("POST", listing, message.as_str())
        }
        ("valid", Some(id)) => {
            println!("Marking comment {id} as resolved");
            let text = rest.first().map(String::as_str).filter(|value| !value.is_empty())
                .unwrap_or("✅ **Validation Passed**");
            ("PATCH", format!("repos/{{owner}}/{{repo}}/issues/comments/{id}"), text)
        }
        ("valid", None) => {
            println!("PR is valid and no comment exists. Nothing to do.");
            return Ok(());
        }
        _ => return Ok(()),
    };
    checked(Command::new("gh").args(["api", "-X", method, &endpoint, "-f"])
        .arg(format!("body={body}{identifier}")).stdout(Stdio::null()))
}

pub fn fluidscan(args: &[String]) -> Result<()> {
    use std::os::unix::fs::PermissionsExt;
    let docker = env::var_os("PATH").is_some_and(|path| env::split_paths(&path)
        .map(|path| path.join("docker"))
        .any(|candidate| candidate.metadata().is_ok_and(|meta| meta.is_file() && meta.permissions().mode() & 0o111 != 0)));
    if !docker {
        return Err(fail_stdout("Error: Docker is not installed"));
    }
    let mut debug = false;
    for arg in args {
        if arg == "--debug" { debug = true; }
        else { return Err(fail_stdout(format_args!("Error: Unknown argument: {arg}"))); }
    }
    let mut mount = env::current_dir()?.into_os_string();
    mount.push(":/repo");
    for (scanner, image, config) in [
        ("sast", "fluidattacks/sast:latest", "/repo/config/fluidattacks/config-sast.yaml"),
        ("sca", "fluidattacks/sca:latest", "/repo/config/fluidattacks/config-sca.yaml"),
    ] {
        let mut command = Command::new("docker");
        command.args(["run", "--rm", "-v"]).arg(&mount);
        if debug { command.args(["-it", image, "/bin/bash"]); }
        else { command.args([image, scanner, "scan", config]); }
        checked(&mut command)?;
    }
    Ok(())
}

fn workflows(path: &Path, found: &mut Vec<PathBuf>) -> Result<()> {
    for entry in fs::read_dir(path)? {
        let entry = entry?;
        let kind = entry.file_type()?;
        let path = entry.path();
        if kind.is_dir() {
            workflows(&path, found)?;
        } else if kind.is_file() && matches!(path.extension().and_then(|ext| ext.to_str()), Some("yaml" | "yml")) {
            found.push(path);
        }
    }
    Ok(())
}

pub fn validate_actions(args: &[String]) -> Result<()> {
    let mut path = Path::new(".github/workflows");
    let mut dry_run = true;
    let mut debug = false;
    let mut args = args.iter();
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--workflows-path" => path = Path::new(args.next().ok_or("Missing --workflows-path value")?),
            "--no-dry-run" => dry_run = false,
            "--debug" => debug = true,
            _ => return Err(fail_stdout(format_args!("Unknown argument: {arg}"))),
        }
    }
    if !path.is_dir() {
        return Err(fail_stdout(format_args!("ERROR: Workflow directory not found: {}", path.display())));
    }
    let uses_line = Regex::new(r#"^[[:space:]]*(-[[:space:]]*)?uses:[[:space:]]*("[^"]+"|'[^']+'|[^[:space:]#]+)"#)?;
    let action = Regex::new(r"\A[^[:space:]@]+@[a-fA-F0-9]{40}\z")?;
    let container = Regex::new(r"\Adocker://[^[:space:]@]+@sha256:[a-fA-F0-9]{64}\z")?;
    let mut files = Vec::new();
    workflows(path, &mut files)?;
    files.sort();
    let mut any_invalid = false;
    for file in files {
        println!("\nProcessing {}...", file.display());
        let content = fs::read_to_string(&file)?;
        if !content.contains("jobs:") {
            return Err(fail_stdout(format_args!("ERROR: The {} workflow does not contain jobs.",
                file.file_name().unwrap_or_default().to_string_lossy())));
        }
        let mut in_jobs = false;
        let mut invalid = false;
        for line in content.lines() {
            if !in_jobs {
                if !line.contains("jobs:") { continue; }
                in_jobs = true;
            } else if !line.is_empty() && !line.starts_with(' ') {
                // The last line of the legacy sed range is included.
                in_jobs = false;
            }
            let Some(captures) = uses_line.captures(line) else { continue };
            let uses = &captures[2];
            let uses = uses.strip_prefix('"').and_then(|s| s.strip_suffix('"'))
                .or_else(|| uses.strip_prefix('\'').and_then(|s| s.strip_suffix('\''))).unwrap_or(uses);
            if debug { println!("DEBUG: Processing uses={uses}"); }
            let valid = uses.starts_with("./") || if uses.starts_with("docker://") {
                container.is_match(uses)
            } else { action.is_match(uses) };
            if valid {
                if debug { println!("DEBUG: {uses} passed all checks."); }
            } else {
                invalid = true;
                let message = format!("{uses} is not pinned to a full commit SHA or container digest.");
                if dry_run { println!("WARNING: {message}"); }
                else { eprintln!("ERROR: {message}"); }
            }
        }
        if invalid { any_invalid = true; }
        else { println!("No issues were found in {}.", file.display()); }
    }
    if any_invalid && !dry_run {
        println!();
        return Err("ERROR: At least one workflow contains an unpinned GitHub Action version.".into());
    }
    Ok(())
}

pub fn validate_labels(args: &[String]) -> Result<()> {
    let [pr] = args else { return Err(fail_stdout("Usage: validate-labels <pr-number>")); };
    let data = output_json(Command::new("gh").args(["pr", "view", pr, "--json", "labels,body"]))?;
    let labels = data["labels"].as_array().ok_or("Expected pull request labels array")?;
    println!("Current labels:");
    let mut report_count = 0;
    let mut feature_flag = false;
    for label in labels {
        let name = label["name"].as_str().unwrap_or("null");
        println!("{name}");
        match name {
            "report: include" | "report: exclude" | "report: highlight" => report_count += 1,
            "feature-flag" => feature_flag = true,
            _ => {}
        }
    }
    let message = match report_count {
        0 => Some("Missing report label. Set exactly one of: `report: include`, `report: exclude` OR `report: highlight`."),
        1 if feature_flag => {
            let key = Regex::new(r"(?i)\Afeature-flag:\s*`[^`]+`")?;
            let body = data["body"].as_str().unwrap_or("null");
            (!body.lines().any(|line| key.is_match(line.trim_start())))
                .then_some("PR body must contain the feature flag key in the format: 'feature-flag: `<feature-flag-key>`'.")
        }
        1 => None,
        _ => Some("Only one report label is allowed: `report: include`, `report: exclude` OR `report: highlight`."),
    };
    if let Some(message) = message {
        println!("valid=false\nmessage={message}");
    } else {
        println!("valid=true");
    }
    Ok(())
}
