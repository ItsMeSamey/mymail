//! Render an upstream Thunderbird Android contribution report between release refs.
use crate::{Exit, Result};
use fancy_regex::Regex;
use serde_json::Value;
use std::{collections::{HashMap, HashSet}, env, fs, path::PathBuf, process::Command};

const API: &str = "https://api.github.com/repos/thunderbird/thunderbird-android";
const WEB: &str = "https://github.com/thunderbird/thunderbird-android";
const DEFAULT_PATTERN: &str = r"^EMAIL_\d+_\d+$";
const USAGE: &str = "Usage: contributors [--head REF] [--changelog-head REF] [-r REGEX] [output_file]";

fn usage_error(message: impl std::fmt::Display) -> Exit {
    Exit { code: 2, message: format!("{USAGE}\n{message}") }
}

struct Args {
    head: Option<String>,
    changelog_head: Option<String>,
    regex: String,
    output: PathBuf,
}

impl Args {
    fn parse(args: &[String]) -> Result<Option<Self>> {
        let mut head = None;
        let mut changelog_head = None;
        let mut regex = DEFAULT_PATTERN.to_owned();
        let mut output = None;
        let mut args = args.iter().map(String::as_str);
        let mut positional = false;
        while let Some(arg) = args.next() {
            if !positional && arg == "--" {
                positional = true;
                continue;
            }
            let (key, inline) = arg.split_once('=').map_or((arg, None), |(k, v)| (k, Some(v)));
            if !positional {
                match key {
                    "-h" | "--help" if inline.is_none() => {
                        println!("{USAGE}");
                        return Ok(None);
                    }
                    "--head" | "--changelog-head" | "--regex" | "-r" => {
                        let value = inline.or_else(|| args.next().filter(|value| !value.starts_with('-')))
                            .ok_or_else(|| usage_error(format_args!("Expected a value after {key}")))?.to_owned();
                        match key {
                            "--head" => head = Some(value),
                            "--changelog-head" => changelog_head = Some(value),
                            _ => regex = value,
                        }
                        continue;
                    }
                    _ if arg.starts_with("-r") && !arg.starts_with("--") => {
                        regex = arg[2..].to_owned();
                        continue;
                    }
                    _ if arg.starts_with('-') && arg.len() > 1 =>
                        return Err(usage_error(format_args!("Unexpected contributor argument: {arg}")).into()),
                    _ => {}
                }
            }
            if output.replace(PathBuf::from(arg)).is_some() {
                return Err(usage_error("Only one contributor output file is allowed").into());
            }
        }
        Ok(Some(Self {
            head: head.filter(|value| !value.is_empty()), changelog_head: changelog_head.filter(|value| !value.is_empty()),
            regex, output: output.unwrap_or_else(|| PathBuf::from("contributors")),
        }))
    }
}

struct GitHub {
    agent: ureq::Agent,
    token: Option<String>,
}

impl GitHub {
    fn new() -> Self {
        Self {
            agent: ureq::AgentBuilder::new().build(),
            token: env::var("GITHUB_TOKEN").ok().filter(|value| !value.is_empty()),
        }
    }

    fn get(&self, url: &str, query: &[(&str, &str)]) -> Result<ureq::Response> {
        // Only send the repository token to the intended API, even when following Link.
        if !url.starts_with("https://api.github.com/") {
            return Err("Unexpected GitHub pagination URL".into());
        }
        let mut request = self.agent.get(url)
            .set("Accept", "application/vnd.github+json")
            .set("User-Agent", "contributors-between-tags");
        if let Some(token) = &self.token {
            request = request.set("Authorization", &format!("Bearer {token}"));
        }
        for &(key, value) in query {
            request = request.query(key, value);
        }
        Ok(request.call()?)
    }

    fn compare(&self, older: &str, newer: &str) -> Result<Vec<Value>> {
        let mut next = Some(format!("{API}/compare/{older}...{newer}?per_page=100"));
        let mut seen = HashSet::new();
        let mut commits = Vec::new();
        while let Some(url) = next.take() {
            if !seen.insert(url.clone()) {
                return Err("GitHub compare pagination repeated a page".into());
            }
            let response = self.get(&url, &[])?;
            let continuation = response.header("Link").and_then(next_link).map(str::to_owned);
            let payload: Value = response.into_json()?;
            if let Some(items) = payload.get("commits") {
                let items = items.as_array().ok_or("GitHub compare commits were not an array")?;
                commits.extend(items.iter().cloned());
            }
            next = continuation;
        }
        Ok(commits)
    }
}

fn next_link(header: &str) -> Option<&str> {
    header.split(',').find_map(|entry| {
        let (url, parameters) = entry.trim().split_once('>')?;
        parameters.split(';').any(|parameter| {
            parameter.trim().strip_prefix("rel=").is_some_and(|rel| rel.trim_matches('"')
                .split_ascii_whitespace().any(|name| name == "next"))
        }).then(|| url.strip_prefix('<')).flatten()
    })
}

fn text<'a>(value: &'a Value, name: &str) -> Result<&'a str> {
    value.as_str().ok_or_else(|| format!("Missing GitHub commit {name}").into())
}

fn date(commit: &Value) -> Result<&str> {
    text(&commit["commit"]["author"]["date"], "author date")
}

pub fn run(args: &[String]) -> Result<()> {
    use std::fmt::Write as _;
    let Some(args) = Args::parse(args)? else { return Ok(()); };
    let pattern = Regex::new(&args.regex)
        .map_err(|error| usage_error(format_args!("Invalid contributor regex: {error}")))?;
    let output = Command::new("git").args([
        "for-each-ref", "--sort=-creatordate", "--format=%(refname:short)", "refs/tags",
    ]).output()?;
    if !output.status.success() {
        return Err(format!("Git tag lookup failed ({}): {}", output.status, String::from_utf8_lossy(&output.stderr)).into());
    }
    let output = String::from_utf8(output.stdout)?;
    let mut tags = Vec::with_capacity(2);
    for tag in output.trim().lines() {
        if pattern.is_match(tag)? {
            tags.push(tag);
            if tags.len() == 2 { break; }
        }
    }
    let no_tags = || format!("Not enough tags matching pattern: {}", args.regex);
    let (older, newer, link_head) = if let Some(head) = args.head.as_deref() {
        let older = *tags.first().ok_or_else(no_tags)?;
        (older, head, args.changelog_head.as_deref().unwrap_or(head))
    } else {
        let [newer, older] = tags.as_slice() else { return Err(no_tags().into()) };
        (*older, *newer, *newer)
    };
    let github = GitHub::new();
    let commits = github.compare(older, newer)?;
    let mut earliest: Vec<(&str, &Value)> = Vec::new();
    let mut author_positions: HashMap<&str, usize> = HashMap::new();
    for commit in &commits {
        let Some(author) = commit["author"]["login"].as_str().filter(|name| !name.is_empty()) else { continue; };
        if matches!(author, "dependabot[bot]" | "email-botmobile[bot]" | "weblate") {
            continue;
        }
        if let Some(&position) = author_positions.get(author) {
            if date(commit)? < date(earliest[position].1)? {
                earliest[position].1 = commit;
            }
        } else {
            author_positions.insert(author, earliest.len());
            earliest.push((author, commit));
        }
    }
    let mut new_contributors = Vec::new();
    for &(author, commit) in &earliest {
        let history: Value = github.get(&format!("{API}/commits"), &[
            ("author", author), ("until", date(commit)?), ("per_page", "2"),
        ])?.into_json()?;
        if !history.as_array().is_some_and(|entries| entries.len() == 1) { continue; }
        let sha = text(&commit["sha"], "SHA")?;
        let pulls: Value = github.get(&format!("{API}/commits/{sha}/pulls"), &[])?.into_json()?;
        if let Some(number) = pulls.get(0).and_then(|pr| pr.get("number")) {
            let number = number.as_str().map(str::to_owned).unwrap_or_else(|| number.to_string());
            new_contributors.push((author, number));
        }
    }
    let mut authors: Vec<_> = earliest.iter().map(|(author, _)| format!("@{author}")).collect();
    authors.sort_by_cached_key(|author| author.to_ascii_lowercase());
    let mut report = format!("\nContributors:\n* Thanks to: {}\n", authors.join(", "));
    if !new_contributors.is_empty() {
        report.push_str("\nNew Contributors:\n");
        for (author, pr) in new_contributors {
            writeln!(report, "* @{author} made their first contribution in #{pr}")?;
        }
    }
    writeln!(report, "\n**Full Changelog**: {WEB}/compare/{older}...{link_head}")?;
    fs::write(args.output, report)?;
    Ok(())
}
