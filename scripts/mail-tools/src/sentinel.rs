//! PR policy checks and authenticated GitHub comment/label orchestration.
use std::env;
use std::process::{Command, Stdio};
use std::sync::LazyLock;

use chrono::{DateTime, Utc};
use regex::Regex;
use serde_json::{json, Value};

use crate::{Exit, Result};

const NEEDS: &str = "pr-sentinel: needs updates";
const READY: &str = "pr-sentinel: ready for review";
const STATUS: &str = "<!-- pr-sentinel-status-comment -->";
const ESCALATED: &str = "<!-- pr-sentinel-escalated -->";
const DAY: i64 = 86_400;
const CLOSE_AFTER: i64 = 3 * DAY;

static SUBJECT: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?s)^(?:feat|fix|docs|style|refactor|test|chore|revert)(?:\([a-zA-Z0-9._ -/:]+\))?!?: (.+)$",
).unwrap());
static INLINE_CODE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"`[^`]*`").unwrap());
static ISSUE: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i)(^|[^\p{Alphabetic}\p{Nd}_])(close|closes|closed|fix|fixes|fixed|resolve|resolves|resolved|part of) #[0-9]+",
).unwrap());
static AI_HEADER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^##\s+AI Disclosure").unwrap());
static HEADER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^##\s").unwrap());
static TICK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*[-*]\s+\[[xX]\]").unwrap());
static COAUTHOR: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?im)^Co-authored-by:").unwrap());

fn linked_issue(body: &str) -> bool {
    let body = body.replace('\r', "");
    let mut fenced = false;
    let mut stripped = String::new();
    for line in body.lines() {
        if line.trim_start().starts_with("```") { fenced = !fenced; }
        else if !fenced {
            stripped.push_str(&INLINE_CODE.replace_all(line, ""));
            stripped.push('\n');
        }
    }
    ISSUE.is_match(&stripped)
}

fn disclosure_ticks(body: &str) -> usize {
    let body = body.replace('\r', "");
    let mut in_section = false;
    body.lines().filter(|line| {
        if AI_HEADER.is_match(line) { in_section = true; }
        else if HEADER.is_match(line) { in_section = false; }
        else { return in_section && TICK.is_match(line); }
        false
    }).count()
}

fn subject_failure(sha: &str, subject: &str) -> Option<String> {
    let Some(groups) = SUBJECT.captures(subject) else {
        return Some(format!("Commit {sha}: subject must follow Conventional Commits."));
    };
    let size = groups[1].chars().count();
    (size > 70).then(|| format!("Commit {sha}: description is {size} chars (max 70)."))
}

fn str_value(value: &Value) -> &str { value.as_str().unwrap_or_default() }
fn text_value(value: &Value) -> &str { str_value(value).trim_end_matches('\n') }

#[derive(Default)]
struct Verdict {
    exempt: bool,
    draft: bool,
    missing_markdown: String,
    topics: Vec<&'static str>,
}

impl Verdict {
    fn compliant(&self) -> bool { self.missing_markdown.is_empty() }

    fn fail(&mut self, item: &str, topic: &'static str) {
        self.missing_markdown.push_str("- [ ] ");
        self.missing_markdown.push_str(item);
        self.missing_markdown.push('\n');
        if !self.topics.contains(&topic) { self.topics.push(topic); }
    }

    fn json(&self) -> Value {
        json!({
            "compliant": self.compliant(), "exempt": self.exempt,
            "exempt_reason": if self.exempt { "bot" } else { "" },
            "draft": self.draft, "missing_markdown": self.missing_markdown,
            "topics": self.topics.join(" "),
        })
    }
}

fn evaluate(pr: &Value, commits: &[Value]) -> Verdict {
    let mut result = Verdict {
        exempt: pr["user"]["type"] == "Bot",
        draft: pr["draft"] == true,
        ..Verdict::default()
    };
    if result.exempt { return result; }
    let body = text_value(&pr["body"]);
    if !SUBJECT.is_match(text_value(&pr["title"])) {
        result.fail("Title must follow Conventional Commits (e.g. `fix(ui): correct padding`).", "commit");
    }
    if !linked_issue(body) {
        result.fail("Link an issue in the description using a closing keyword (e.g. `Closes #123`).", "issue");
    }
    match disclosure_ticks(body) {
        0 => result.fail("Complete the **AI Disclosure** section (tick exactly one box).", "workflow"),
        1 => (),
        count => result.fail(&format!("AI Disclosure has {count} boxes ticked; tick exactly one."), "workflow"),
    }

    let mut merges = Vec::new();
    for commit in commits {
        let sha: String = str_value(&commit["sha"]).chars().take(7).collect();
        if commit["parents"].as_array().is_some_and(|parents| parents.len() >= 2) {
            merges.push(format!("`{sha}`"));
            continue;
        }
        let message = text_value(&commit["commit"]["message"]);
        let subject = message.split('\n').next().unwrap_or_default();
        if let Some(item) = subject_failure(&sha, subject) { result.fail(&item, "commit"); }
        if COAUTHOR.is_match(message) {
            result.fail(&format!("Commit {sha}: remove the `Co-authored-by:` trailer."), "workflow");
        }
    }
    if !merges.is_empty() {
        result.fail(&format!("Merge commit(s) found ({}) — rebase onto the base branch instead of merging.", merges.join(", ")), "workflow");
    }
    result
}

fn status_body(verdict: &Verdict) -> String {
    let mut body = format!(
        "🤖 **PR Sentinel — this PR isn't ready to merge yet**\n\nPlease address the following so a maintainer can review:\n\n{}\n",
        verdict.missing_markdown.trim_end_matches('\n')
    );
    if !verdict.topics.is_empty() {
        body.push_str("\n📖 **How to fix**\n\n");
        for (topic, line) in [
            ("commit", "- Conventional Commit title & commit messages: [Git Commit Guide](https://github.com/thunderbird/thunderbird-android/blob/main/docs/contributing/git-commit-guide.md#-commit-message-format)\n"),
            ("issue", "- Linking an issue: [Linking a pull request to an issue](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue#linking-a-pull-request-to-an-issue-using-a-keyword)\n"),
            ("workflow", "- All checks & auto-close policy: [Contribution Workflow](https://github.com/thunderbird/thunderbird-android/blob/main/docs/contributing/contribution-workflow.md#-automated-pr-checks-pr-sentinel)\n"),
        ] {
            if verdict.topics.contains(&topic) { body.push_str(line); }
        }
        body.push('\n');
    }
    body.push_str("_This check runs automatically. Update the PR to resolve it; PRs left unresolved are auto-closed 3 days after this first notice._\n\n");
    body.push_str(STATUS);
    body
}

const REPO: &str = "repos/{owner}/{repo}";

trait Transport {
    fn read(&self, args: &[&str]) -> Result<Vec<u8>>;
    fn write(&self, args: &[&str]) -> Result<()>;
    fn exists(&self, args: &[&str]) -> Result<bool>;
}

struct GitHub;

impl Transport for GitHub {
    fn read(&self, args: &[&str]) -> Result<Vec<u8>> {
        let output = Command::new("gh").args(args).stderr(Stdio::inherit()).output()?;
        if !output.status.success() { return Err(format!("gh read failed ({})", output.status).into()); }
        Ok(output.stdout)
    }
    fn write(&self, args: &[&str]) -> Result<()> {
        let status = Command::new("gh").args(args).stdout(Stdio::null()).status()?;
        if !status.success() { return Err(format!("gh write failed ({status})").into()); }
        Ok(())
    }
    fn exists(&self, args: &[&str]) -> Result<bool> {
        Ok(Command::new("gh").args(args).stdout(Stdio::null()).stderr(Stdio::null()).status()?.success())
    }
}

fn pages(bytes: &[u8]) -> Result<Vec<Value>> {
    let mut items = Vec::new();
    for page in serde_json::Deserializer::from_slice(bytes).into_iter::<Vec<Value>>() {
        items.extend(page?);
    }
    Ok(items)
}

fn status_comment(bytes: &[u8], author: &str) -> Result<Option<Value>> {
    Ok(pages(bytes)?.into_iter().find(|comment| {
        comment["user"]["login"] == author && str_value(&comment["body"]).contains(STATUS)
    }))
}

fn encoded_label(label: &str) -> String {
    let mut encoded = String::new();
    for byte in label.bytes() {
        if byte.is_ascii_alphanumeric() || b"-._~".contains(&byte) { encoded.push(char::from(byte)); }
        else { encoded.push_str(&format!("%{byte:02X}")); }
    }
    encoded
}

struct Sentinel<T> { gh: T, dry_run: bool }

impl<T: Transport> Sentinel<T> {
    fn write(&self, args: &[&str]) -> Result<()> {
        if self.dry_run {
            eprintln!("[dry-run] would run: gh {}", args.join(" "));
            Ok(())
        } else { self.gh.write(args) }
    }

    fn pr_bytes(&self, number: &str) -> Result<Vec<u8>> {
        self.gh.read(&["api", &format!("{REPO}/pulls/{number}")])
    }

    fn verdict(&self, number: &str) -> Result<Verdict> {
        let pr = match nonempty_env("PR_JSON") {
            Some(pr) => pr.into_bytes(),
            None => self.pr_bytes(number)?,
        };
        let commits = match nonempty_env("COMMITS_JSON") {
            Some(commits) => commits.into_bytes(),
            None => self.gh.read(&["api", "--paginate", &format!("{REPO}/pulls/{number}/commits")])?,
        };
        Ok(evaluate(&serde_json::from_slice(&pr)?, &pages(&commits)?))
    }

    fn status(&self, number: &str) -> Result<Option<Value>> {
        let author = nonempty_env("PR_SENTINEL_COMMENT_AUTHOR").ok_or("Set the trusted Sentinel comment author")?;
        let bytes = self.gh.read(&["api", "--paginate", &format!("{REPO}/issues/{number}/comments")])?;
        status_comment(&bytes, &author)
    }

    fn comment(&self, method: &str, endpoint: &str, body: &str) -> Result<()> {
        self.write(&["api", "-X", method, endpoint, "-f", &format!("body={body}")])
    }

    fn remove_status(&self, number: &str) -> Result<()> {
        if let Some(id) = self.status(number)?.as_ref().and_then(comment_id) {
            self.write(&["api", "-X", "DELETE", &format!("{REPO}/issues/comments/{id}")])?;
        }
        Ok(())
    }

    fn remove_label(&self, number: &str, label: &str) {
        let _ = self.write(&["api", "-X", "DELETE", &format!("{REPO}/issues/{number}/labels/{}", encoded_label(label))]);
    }

    fn mark(&self, number: &str, label: &str) -> Result<()> {
        self.remove_label(number, if label == READY { NEEDS } else { READY });
        if !self.gh.exists(&["api", &format!("{REPO}/labels/{}", encoded_label(label))]).unwrap_or(false) {
            println!("::error::Label '{label}' is missing — a maintainer must create it.");
            return Err(Exit { code: 1, message: String::new() }.into());
        }
        self.write(&["api", "-X", "POST", &format!("{REPO}/issues/{number}/labels"), "-f", &format!("labels[]={label}")])
    }

    fn report(&self, number: &str) -> Result<()> {
        let verdict = self.verdict(number)?;
        if verdict.draft {
            self.remove_status(number)?;
            self.remove_label(number, NEEDS);
            self.remove_label(number, READY);
            println!("PR #{number}: draft; skipping Sentinel checks.");
        } else if verdict.compliant() {
            self.remove_status(number)?;
            self.mark(number, READY)?;
            println!("PR #{number}: compliant; marked ready for review.");
        } else {
            let body = status_body(&verdict);
            if let Some(id) = self.status(number)?.as_ref().and_then(comment_id) {
                self.comment("PATCH", &format!("{REPO}/issues/comments/{id}"), &body)?;
            } else {
                self.comment("POST", &format!("{REPO}/issues/{number}/comments"), &body)?;
            }
            self.mark(number, NEEDS)?;
            println!("::error::PR #{number} is not ready to merge — see the PR Sentinel comment.");
            return Err(Exit { code: 1, message: String::new() }.into());
        }
        Ok(())
    }

    fn escalate(&self, number: &str, now: i64) -> Result<()> {
        let pr: Value = serde_json::from_slice(&self.pr_bytes(number)?)?;
        if pr["draft"] == true {
            println!("PR #{number}: draft; skipping.");
            return Ok(());
        }
        let status = self.status(number)?;
        let Some(status) = status.filter(|comment| !str_value(&comment["created_at"]).is_empty()) else {
            println!("PR #{number}: no status comment; skipping.");
            return Ok(());
        };
        let since = DateTime::parse_from_rfc3339(str_value(&status["created_at"]))?.timestamp();
        let age = now.saturating_sub(since);
        let author = pr["user"]["login"].as_str().unwrap_or("null");
        match escalation(age) {
            Escalation::None => println!("PR #{number}: age {age}s (<24h); no action."),
            Escalation::Warn => {
                let body = text_value(&status["body"]);
                if body.contains(ESCALATED) {
                    println!("PR #{number}: already escalated; not re-notifying.");
                    return Ok(());
                }
                let id = comment_id(&status).ok_or("Trusted Sentinel status comment is missing its ID")?;
                let closes = display_epoch(since + CLOSE_AFTER)?;
                let banner = format!("> ⚠️ @{author} — this PR will be **auto-closed on {closes}** if the items below are not resolved.");
                let body = format!("{banner}\n\n{body}\n{ESCALATED}");
                self.comment("PATCH", &format!("{REPO}/issues/comments/{id}"), &body)?;
                let pref = if self.dry_run { "[dry-run] would escalate" } else { "escalated" };
                println!("PR #{number}: {pref} (close on {closes})");
            }
            Escalation::Close => {
                let body = format!("🤖 @{author} — closing this PR because the required items were not resolved within 3 days. Please address them and reopen. {STATUS}");
                self.comment("POST", &format!("{REPO}/issues/{number}/comments"), &body)?;
                self.write(&["pr", "close", number])?;
                let action = if self.dry_run { "[dry-run] would close" } else { "closed" };
                println!("PR #{number}: {action}");
            }
        }
        Ok(())
    }
}

fn comment_id(value: &Value) -> Option<u64> { value["id"].as_u64() }

#[derive(PartialEq, Eq, Debug)]
enum Escalation { None, Warn, Close }

fn escalation(age: i64) -> Escalation {
    if age >= CLOSE_AFTER { Escalation::Close }
    else if age >= DAY { Escalation::Warn }
    else { Escalation::None }
}

fn display_epoch(epoch: i64) -> Result<String> {
    Ok(DateTime::<Utc>::from_timestamp(epoch, 0)
        .ok_or("invalid close timestamp")?.format("%Y-%m-%d %H:%M UTC").to_string())
}

fn nonempty_env(name: &str) -> Option<String> { env::var(name).ok().filter(|s| !s.is_empty()) }

fn usage_error(message: String) -> Exit { Exit { code: 2, message } }

pub fn run(args: &[String]) -> Result<()> {
    let usage = "Usage: mail-tools sentinel <checks|evaluate|escalate|report> <pr-number> [--dry-run]";
    let Some((action, args)) = args.split_first() else { return Err(usage_error(usage.into()).into()); };
    let action = action.as_str();
    match action {
        "checks" | "evaluate" | "escalate" | "report" => (),
        "-h" | "--help" => { println!("{usage}"); return Ok(()); }
        _ => return Err(usage_error(format!("Unknown Sentinel command: {action}\n{usage}")).into()),
    }
    let mut dry_run = matches!(nonempty_env("DRY_RUN").as_deref(), Some("1" | "true"));
    let mut number = None;
    for arg in args {
        match arg.as_str() {
            "-h" | "--help" => {
                println!("{usage}\nEnvironment: GH_TOKEN, GH_REPO; PR_JSON and COMMITS_JSON (evaluate/report fixtures); PR_SENTINEL_COMMENT_AUTHOR (trusted login); DRY_RUN and NOW_EPOCH (escalation clock override for NOW_EPOCH).");
                return Ok(());
            }
            "--dry-run" if matches!(action, "escalate" | "report") => dry_run = true,
            _ if arg.starts_with('-') => return Err(usage_error(format!("Unknown option: {arg}\n{usage}")).into()),
            _ if number.is_some() => return Err(usage_error(format!("Unexpected argument: {arg}\n{usage}")).into()),
            _ => number = Some(arg.as_str()),
        }
    }
    let number = number.filter(|s| !s.is_empty()).ok_or_else(|| usage_error(format!("<pr-number> is required.\n{usage}")))?;
    if !number.bytes().all(|b| b.is_ascii_digit()) {
        return Err(usage_error(format!("<pr-number> must be numeric: {number}")).into());
    }
    let sentinel = Sentinel { gh: GitHub, dry_run };
    match action {
        "checks" | "evaluate" => println!("{}", serde_json::to_string_pretty(&sentinel.verdict(number)?.json())?),
        "report" => sentinel.report(number)?,
        "escalate" => {
            let now = nonempty_env("NOW_EPOCH").map(|s| s.parse()).transpose()?.unwrap_or_else(|| Utc::now().timestamp());
            sentinel.escalate(number, now)?;
        }
        _ => unreachable!(),
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    fn pr(title: &str, body: &str, author: &str, draft: bool) -> Value {
        json!({"title":title,"body":body,"user":{"type":author},"draft":draft})
    }

    fn commit(sha: &str, message: &str, parents: usize) -> Value {
        json!({"sha":sha,"commit":{"message":message},"parents":vec![json!({});parents]})
    }

    const GOOD_BODY: &str = "Closes #1\n\n## AI Disclosure\n- [x] a\n- [ ] b";
    const NO_ISSUE: &str = "no link\n\n## AI Disclosure\n- [x] a";

    #[test]
    fn pure_checks() {
        for title in ["feat(ui): add thing", "fix: bug", "feat(x-y)!: breaking"] {
            assert!(SUBJECT.is_match(title), "{title}");
        }
        for title in ["add thing", "ci: add thing", "feat:"] {
            assert!(!SUBJECT.is_match(title), "{title}");
        }
        for body in ["Closes #12", "text fixes #9", "Part of #12", "See `foo` then Closes #8"] {
            assert!(linked_issue(body), "{body}");
        }
        for body in ["prefixes #5", "no link", "e.g. `Closes #1234`", "intro\n```\nCloses #7\n```\noutro"] {
            assert!(!linked_issue(body), "{body}");
        }
        assert_eq!(disclosure_ticks("## AI Disclosure\r\n- [ ] no\r\n- [X] assisted\r\n## Checklist\r\n- [x] read"), 1);
        assert_eq!(disclosure_ticks("## AI Disclosure\n- [ ] no\n## Checklist\n- [x] read"), 0);
        assert_eq!(disclosure_ticks("## AI Disclosure\n- [x] no\n* [x] assisted"), 2);
        assert!(subject_failure("abc1234", "feat: ok").is_none());
        assert!(subject_failure("abc1234", "bad subject").is_some());
        assert!(subject_failure("abc1234", "build: several changes").is_some());
        assert!(subject_failure("abc1234", &format!("feat: {}", "é".repeat(70))).is_none());
        assert!(subject_failure("abc1234", &format!("feat: {}", "x".repeat(71))).is_some());
        assert!(!COAUTHOR.is_match("feat: ok\n\nbody"));
        for trailer in ["Co-authored-by", "Co-Authored-By", "co-authored-by"] {
            assert!(COAUTHOR.is_match(&format!("feat: ok\n\n{trailer}: A <a@x.com>")));
        }
    }

    #[test]
    fn verdicts_and_relevant_help() {
        let good = commit("abc1234def", "feat: ok", 1);
        let bad = commit("abc1234def", "nope\n\nCo-authored-by: X <x@x.com>", 1);
        let merge = commit("m111111", "Merge branch main", 2);
        assert!(evaluate(&pr("feat: x", GOOD_BODY, "User", false), &[good.clone()]).compliant());
        let mut user = pr("bad title", "no link\n\n## AI Disclosure\n- [ ] a", "User", false);
        user["author_association"] = json!("MEMBER");
        let verdict = evaluate(&user, &[bad.clone()]);
        assert!(!verdict.exempt && !verdict.compliant());
        assert_eq!(verdict.topics, ["commit", "issue", "workflow"]);
        assert!(verdict.missing_markdown.contains("AI Disclosure"));
        assert!(verdict.missing_markdown.contains("Commit abc1234: remove"));
        let issue = evaluate(&pr("feat: x", NO_ISSUE, "User", false), &[good.clone()]);
        assert_eq!(issue.topics, ["issue"]);
        let help = status_body(&issue);
        assert!(help.contains("Linking an issue:"));
        assert!(!help.contains("Git Commit Guide"));
        assert!(help.ends_with(STATUS));
        let bot = evaluate(&pr("bad", "no link", "Bot", false), &[bad, merge.clone()]);
        assert_eq!(bot.json(), json!({"compliant":true,"exempt":true,"exempt_reason":"bot","draft":false,"missing_markdown":"","topics":""}));
        let merged = evaluate(&pr("feat: x", GOOD_BODY, "User", false), &[good, merge]);
        assert_eq!(merged.topics, ["workflow"]);
        assert!(merged.missing_markdown.contains("Merge commit(s) found (`m111111`)"));
        assert!(merged.missing_markdown.contains("rebase"));
        assert!(evaluate(&pr("bad", "", "User", true), &[]).draft);
    }

    #[test]
    fn trusted_paginated_comment_and_escalation_dates() -> Result<()> {
        let first = json!([{"id":1,"user":{"login":"human"},"body":STATUS}]);
        let second = json!([{
            "id": 2, "user":{"login":"sentinel[bot]"}, "created_at":"2026-11-01T00:00:00Z",
            "body":format!("banner\nchecklist\n{STATUS}\n{ESCALATED}"),
        }]);
        let comment = status_comment(format!("{first}\n{second}").as_bytes(), "sentinel[bot]")?.unwrap();
        assert_eq!(comment_id(&comment), Some(2));
        assert_eq!(comment["created_at"], "2026-11-01T00:00:00Z");
        assert!(str_value(&comment["body"]).contains("checklist"));
        assert!(str_value(&comment["body"]).contains(ESCALATED));
        for (age, expected) in [(0, Escalation::None), (86399, Escalation::None), (86400, Escalation::Warn), (259199, Escalation::Warn), (259200, Escalation::Close)] {
            assert_eq!(escalation(age), expected);
        }
        assert_eq!(DateTime::parse_from_rfc3339("1970-01-01T00:00:00Z")?.timestamp(), 0);
        assert_eq!(DateTime::parse_from_rfc3339("2020-01-01T00:00:00Z")?.timestamp(), 1_577_836_800);
        assert_eq!(display_epoch(0)?, "1970-01-01 00:00 UTC");
        Ok(())
    }

    #[derive(Default)]
    struct Mock(RefCell<Vec<String>>);
    impl Transport for Mock {
        fn read(&self, _: &[&str]) -> Result<Vec<u8>> { unreachable!() }
        fn write(&self, args: &[&str]) -> Result<()> { self.0.borrow_mut().push(args.join(" ")); Ok(()) }
        fn exists(&self, args: &[&str]) -> Result<bool> { self.write(args)?; Ok(true) }
    }

    #[test]
    fn label_transitions_and_dry_run() -> Result<()> {
        for (add, remove) in [(READY, NEEDS), (NEEDS, READY)] {
            let sentinel = Sentinel { gh: Mock::default(), dry_run: false };
            sentinel.mark("1", add)?;
            let calls = sentinel.gh.0.into_inner();
            assert_eq!(calls, [
                format!("api -X DELETE {REPO}/issues/1/labels/{}", encoded_label(remove)),
                format!("api {REPO}/labels/{}", encoded_label(add)),
                format!("api -X POST {REPO}/issues/1/labels -f labels[]={add}"),
            ]);
        }
        let sentinel = Sentinel { gh: Mock::default(), dry_run: false };
        sentinel.remove_label("1", NEEDS);
        sentinel.remove_label("1", READY);
        assert_eq!(sentinel.gh.0.into_inner(), [
            format!("api -X DELETE {REPO}/issues/1/labels/pr-sentinel%3A%20needs%20updates"),
            format!("api -X DELETE {REPO}/issues/1/labels/pr-sentinel%3A%20ready%20for%20review"),
        ]);
        for dry_run in [false, true] {
            let sentinel = Sentinel { gh: Mock::default(), dry_run };
            sentinel.write(&["api", "-X", "POST", "repos/o/r/issues/1/comments", "-f", "body=x"])?;
            assert_eq!(sentinel.gh.0.borrow().len(), if dry_run { 0 } else { 1 });
        }
        Ok(())
    }
}
