// SPDX-License-Identifier: Apache-2.0
//! Monthly GitHub merged pull request reports.
use crate::Result;
use regex::Regex;
use serde_json::Value;
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::Path;
use std::process::{Command, Stdio};

const REPO: &str = "email/email-android";
const BRANCHES: [&str; 3] = ["main", "beta", "release"];

fn git(repo: &Path) -> Command {
    let mut command = Command::new("git");
    command.arg("-C").arg(repo);
    command
}

fn execute(command: &mut Command) -> Result<()> {
    let status = command.status()?;
    if !status.success() {
        return Err(format!("{command:?} exited with {status}").into());
    }
    Ok(())
}

fn capture(command: &mut Command) -> Result<Vec<u8>> {
    let output = command.stderr(Stdio::inherit()).output()?;
    if !output.status.success() {
        return Err(format!("{command:?} exited with {}", output.status).into());
    }
    Ok(output.stdout)
}

fn version(repo: &Path, sha: &str, branch: &str) -> Result<String> {
    let reference = format!("origin/{branch}");
    if !git(repo)
        .args(["merge-base", "--is-ancestor", sha, &reference])
        .stderr(Stdio::null())
        .status()?
        .success()
    {
        return Ok("-".into());
    }
    let pattern = if branch == "beta" { "EMAIL_*b*" } else { "EMAIL_*" };
    let tags = String::from_utf8(capture(git(repo).args([
        "tag", "--list", pattern, "--contains", sha, "--sort=version:refname",
    ]))?)?;
    Ok(tags
        .lines()
        .find(|tag| branch == "beta" || !tag.contains('b'))
        .unwrap_or("Not released yet")
        .to_owned())
}

fn report_status(labels: &Value) -> &'static str {
    for (label, status) in [
        ("report: highlight", "Highlight"),
        ("report: include", "Include"),
        ("report: exclude", "Exclude"),
    ] {
        if labels.as_array().is_some_and(|labels| labels.iter().any(|value| value["name"] == label)) {
            return status;
        }
    }
    "Review"
}

fn raw(value: &Value) -> String {
    match value {
        Value::String(text) => text.trim_end_matches('\n').to_owned(),
        other => other.to_string(),
    }
}

fn raw_or(value: &Value, default: &str) -> String {
    if value.is_null() || value == false {
        default.to_owned()
    } else {
        raw(value)
    }
}

fn csv_row(out: &mut File, fields: &[&str]) -> Result<()> {
    for (index, field) in fields.iter().enumerate() {
        if index != 0 {
            write!(out, ",")?;
        }
        write!(out, "\"{}\"", field.replace('"', "\"\""))?;
    }
    writeln!(out)?;
    Ok(())
}

fn invalid() -> crate::Exit {
    crate::Exit { code: 1, message: String::new() }
}

pub fn run(args: &[String]) -> Result<()> {
    if !(2..=4).contains(&args.len()) {
        println!("Usage: mail-tools merged-pr-report YEAR MONTH [TARGET_DIR] [--skip-excluded]");
        println!("Example: mail-tools merged-pr-report 2026 02");
        println!("Example: mail-tools merged-pr-report 2026 02 ./reports");
        println!("Example: mail-tools merged-pr-report 2026 02 . --skip-excluded");
        return Err(invalid().into());
    }
    let year = &args[0];
    let month = &args[1];
    let target = args.get(2).filter(|arg| *arg != "--skip-excluded").map_or(".", String::as_str);
    let skip = args.get(2).is_some_and(|arg| arg == "--skip-excluded")
        || args.get(3).is_some_and(|arg| arg == "--skip-excluded");
    if year.len() != 4 || !year.bytes().all(|byte| byte.is_ascii_digit()) {
        println!("Error: YEAR must be a four-digit number (e.g. 2026)");
        return Err(invalid().into());
    }
    let number = if month.len() == 2 && month.bytes().all(|byte| byte.is_ascii_digit()) {
        month.parse::<u32>()?
    } else {
        0
    };
    let y = year.parse::<u32>()?;
    let days = match number {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if y % 4 == 0 && (y % 100 != 0 || y % 400 == 0) => 29,
        2 => 28,
        _ => {
            println!("Error: MONTH must be two digits (01-12)");
            return Err(invalid().into());
        }
    };
    let start = format!("{year}-{month}-01");
    let end = format!("{year}-{month}-{days}");
    let target = Path::new(target);
    fs::create_dir_all(target)?;
    let markdown = target.join(format!("merged-prs-{year}-{month}.md"));
    let csv = target.join(format!("merged-prs-{year}-{month}.csv"));

    let repo = tempfile::tempdir()?;
    let repo = repo.path();
    println!("Preparing temporary repo for tag analysis in {}...", repo.display());
    execute(Command::new("git").args(["init", "-q"]).arg(repo))?;
    execute(git(repo).args(["remote", "add", "origin", &format!("https://github.com/{REPO}.git")]))?;
    println!("Fetching tags and branch heads from origin...");
    execute(git(repo).args(["fetch", "origin", "main", "beta", "release", "--tags", "--quiet"]))?;

    let mut md = File::create(&markdown)?;
    let mut sheet = File::create(&csv)?;
    writeln!(md, "# Merged PR Report ({year}-{month})\n\n**Repository:** {REPO}  \n**Range:** {start} -> {end}\n")?;
    writeln!(sheet, "Branch,Number,Merged,Author,Title,Report,Feature Flag,Beta,Release,SHA,URL,Comment")?;
    let pattern = Regex::new(r"(?m)^feature-flag:\s*`([^`]+)`$")?;
    let range = format!("merged:{start}..{end}");
    let mut tags = HashMap::new();

    for branch in BRANCHES {
        println!("Processing {branch}...");
        writeln!(md, "## Branch: {branch}\n\n| PR | Merged | Title | Report | Feature Flag | Beta | Release |\n|---|---|---|---|---|---|---|")?;
        let mut prs: Vec<Value> = serde_json::from_slice(&capture(Command::new("gh").args([
            "pr", "list", "--repo", REPO, "--state", "merged", "--base", branch,
            "--search", &range, "--json", "number,title,body,url,mergedAt,mergeCommit,labels,author",
            "--limit", "1000",
        ]))?)?;
        prs.sort_by(|a, b| a["mergedAt"].as_str().cmp(&b["mergedAt"].as_str()));
        if prs.is_empty() {
            writeln!(md, "| - | - | - | _No merged PRs in this range._ | - | - | - |")?;
        }
        for pr in prs {
            let status = report_status(&pr["labels"]);
            if skip && status == "Exclude" {
                continue;
            }
            let number = raw(&pr["number"]);
            let title = raw(&pr["title"]);
            let url = raw(&pr["url"]);
            let merged = pr["mergedAt"].as_str().ok_or("PR is missing mergedAt")?.split('T').next().unwrap_or("");
            let sha = raw_or(&pr["mergeCommit"]["oid"], "");
            let author = raw_or(&pr["author"]["login"], "ghost");
            let body = pr["body"].as_str().unwrap_or("").replace('\r', "");
            // jq capture emits no row on a nonmatch; the shell captured that as an empty field.
            let flag = pattern.captures(&body).and_then(|captures| captures.get(1))
                .map_or("", |flag| flag.as_str().trim_end_matches('\n'));
            let (beta, release) = if sha.is_empty() {
                ("-", "-")
            } else {
                use std::collections::hash_map::Entry;
                let versions = match tags.entry(sha.clone()) {
                    Entry::Occupied(entry) => entry.into_mut(),
                    Entry::Vacant(entry) => entry.insert((version(repo, &sha, "beta")?, version(repo, &sha, "release")?)),
                };
                (versions.0.as_str(), versions.1.as_str())
            };
            let md_title = title.replace('|', "\\|");
            writeln!(md, "| [#{number}]({url}) | {merged} | {md_title} | {status} | {flag} | {beta} | {release} |")?;
            csv_row(&mut sheet, &[branch, &number, merged, &author, &title, status, flag, beta, release, &sha, &url, ""])?;
        }
        writeln!(md)?;
    }
    println!("Wrote Markdown report to {}", markdown.display());
    println!("Wrote CSV report to {}", csv.display());
    Ok(())
}
