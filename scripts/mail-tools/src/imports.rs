use crate::{repo_root, Exit, Result};
use regex::Regex;
use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::LazyLock;

static IMPORT: LazyLock<Regex> = LazyLock::new(|| {
    let identifier = r"(?:`[^`\n]+`|[\w*]+)";
    Regex::new(&format!(r"(?m)(?:^|;)[ \t]*import\s+({identifier}(?:\s*\.\s*{identifier})*)")).unwrap()
});
static PACKAGE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?m)^\s*package\s+([\w.`]+)").unwrap());
static QUOTED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r####"//[^\n]*|/\*|"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`[^`\n]*`"####).unwrap()
});
static COMMENT_MARK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"/\*|\*/").unwrap());

fn rule(name: &str) -> Option<&'static str> {
    if name == "android.util.Log" || name.starts_with("timber.log.") {
        return Some("Inject Mail's Logger.");
    }
    if ["com.google.common.truth", "org.hamcrest", "org.assertj", "org.junit.Assert", "junit.framework"]
        .iter()
        .any(|prefix| name.starts_with(*prefix))
    {
        return Some("Use assertk (ADR-0003).");
    }
    if name.starts_with("kotlin.test.")
        && !matches!(name, "kotlin.test.Test" | "kotlin.test.BeforeTest" | "kotlin.test.AfterTest" | "kotlin.test.Ignore")
    {
        return Some("Use assertk for assertions and kotlin.test for test annotations.");
    }
    None
}

/// Mask comments and literals, keeping byte offsets and line numbers.
fn mask_literals(source: &str) -> String {
    let mut masked = String::with_capacity(source.len());
    let mut pos = 0;
    while let Some(token) = QUOTED.find_at(source, pos) {
        masked.push_str(&source[pos..token.start()]);
        let end = match token.as_str() {
            "\"\"\"" => source[token.end()..]
                .find("\"\"\"")
                .map_or(source.len(), |offset| token.end() + offset + 3),
            "/*" => {
                let mut depth = 1;
                COMMENT_MARK
                    .find_iter(&source[token.end()..])
                    .find(|mark| {
                        if mark.as_str() == "/*" { depth += 1 } else { depth -= 1 }
                        depth == 0
                    })
                    .map_or(source.len(), |mark| token.end() + mark.end())
            }
            _ => token.end(),
        };
        let body = &source[token.start()..end];
        if body.starts_with('`') {
            masked.push_str(body);
        } else {
            masked.extend(body.bytes().map(|byte| if byte == b'\n' { '\n' } else { ' ' }));
        }
        pos = end;
    }
    masked.push_str(&source[pos..]);
    masked
}

#[derive(Default)]
struct Source {
    package: String,
    violations: Vec<(String, usize)>,
}

type Sources = BTreeMap<PathBuf, Source>;
type MoveKey<'a> = (&'a str, &'a str, &'a str, &'a std::ffi::OsStr);

fn move_key<'a>(path: &'a Path, source: &'a Source) -> Option<MoveKey<'a>> {
    if source.package.is_empty() {
        return None;
    }
    let parts: Vec<_> = path.iter().collect();
    let source_set = if let Some(index) = parts.iter().position(|part| *part == "src") {
        parts.get(index + 1)?
    } else if parts.len() >= 3
        && parts[0] == "tools"
        && parts[1] == "reader-qa"
        && parts[2] == "files"
    {
        parts.get(3)?
    } else {
        return None;
    };
    let source_set = match source_set.to_str()? {
        "commonMain" | "androidMain" | "jvmMain" => "main",
        "commonTest" | "androidUnitTest" | "androidHostTest" | "jvmTest" => "test",
        "androidInstrumentedTest" => "androidTest",
        other => other,
    };
    let area = match parts.first()?.to_str() {
        Some(area @ ("tools" | "docs")) => area,
        _ => "code",
    };
    Some((area, source_set, &source.package, parts.last()?))
}

fn scan(source: &str) -> Source {
    let header = mask_literals(source);
    let package = PACKAGE.captures(&header).map_or_else(String::new, |c| c[1].to_owned());
    let mut violations = Vec::new();
    let (mut offset, mut line) = (0, 1);
    for capture in IMPORT.captures_iter(&header) {
        let matched = capture.get(1).expect("import capture");
        let name: String = matched.as_str().chars()
            .filter(|c| *c != '`' && !c.is_whitespace())
            .collect();
        if rule(&name).is_some() {
            line += header.as_bytes()[offset..matched.start()].iter().filter(|&&b| b == b'\n').count();
            offset = matched.start();
            violations.push((name, line));
        }
    }
    Source { package, violations }
}

fn git(root: &Path) -> Command {
    let mut command = Command::new("git");
    command.arg("-C").arg(root);
    command
}

fn git_output(root: &Path, args: &[&str]) -> Result<Vec<u8>> {
    let output = git(root).args(args).stderr(Stdio::inherit()).output()?;
    if !output.status.success() {
        return Err(format!("git {} failed ({})", args.join(" "), output.status).into());
    }
    Ok(output.stdout)
}

fn filename(bytes: &[u8]) -> PathBuf {
    #[cfg(unix)]
    {
        use std::os::unix::ffi::OsStrExt;
        std::ffi::OsStr::from_bytes(bytes).into()
    }
    #[cfg(not(unix))]
    String::from_utf8_lossy(bytes).as_ref().into()
}

fn project_sources(root: &Path) -> Result<Vec<PathBuf>> {
    let files = git_output(root, &["ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "*.kt", "*.kts"])?;
    Ok(files.split(|&b| b == 0).filter(|name| !name.is_empty()).map(|name| root.join(filename(name))).collect())
}

fn revision_sources(root: &Path, revision: &str) -> Result<Sources> {
    let tree = String::from_utf8(git_output(root, &["rev-parse", "--verify", "--end-of-options", &format!("{revision}^{{tree}}")])?)?;
    let rows = git_output(root, &["ls-tree", "-r", "-z", tree.trim()])?;
    let mut blobs = git(root).args(["cat-file", "--batch"])
        .stdin(Stdio::piped()).stdout(Stdio::piped()).spawn()?;
    let mut input = blobs.stdin.take().expect("Git input pipe");
    let mut output = BufReader::new(blobs.stdout.take().expect("Git output pipe"));
    let read = (|| -> Result<Sources> {
        let mut sources = Sources::new();
        let mut response = String::new();
        let mut data = Vec::new();
        for row in rows.split(|&b| b == 0).filter(|row| !row.is_empty()) {
            let tab = row.iter().position(|&b| b == b'\t').ok_or("Malformed git tree row")?;
            let name = &row[tab + 1..];
            let mut metadata = row[..tab].split(|&b| b == b' ');
            let (mode, kind, digest) = (metadata.next(), metadata.next(), metadata.next());
            if kind != Some(b"blob".as_slice()) || mode == Some(b"120000".as_slice())
                || !(name.ends_with(b".kt") || name.ends_with(b".kts"))
            {
                continue;
            }
            let digest = digest.ok_or("Missing Git object ID")?;
            input.write_all(digest)?;
            input.write_all(b"\n")?;
            input.flush()?;
            response.clear();
            output.read_line(&mut response)?;
            let mut words = response.split_whitespace();
            if words.next().map(str::as_bytes) != Some(digest) || words.next() != Some("blob") {
                return Err("Git did not return the requested source blob".into());
            }
            let length = words.next().ok_or("Missing Git blob length")?.parse()?;
            if words.next().is_some() {
                return Err("Git did not return the requested source blob".into());
            }
            data.resize(length, 0);
            output.read_exact(&mut data)?;
            let mut newline = [0];
            output.read_exact(&mut newline)?;
            if newline != [b'\n'] {
                return Err("Incomplete Git source blob".into());
            }
            sources.insert(filename(name), scan(std::str::from_utf8(&data)?));
        }
        Ok(sources)
    })();
    drop(input);
    drop(output);
    let status = blobs.wait()?;
    let sources = read?;
    if !status.success() {
        return Err("Git could not read the comparison tree".into());
    }
    Ok(sources)
}

fn previous_sources<'a>(old: &'a Sources, current: &'a Sources) -> HashMap<&'a Path, &'a Source> {
    let mut matched = HashMap::new();
    let mut added = HashMap::<_, Vec<_>>::new();
    let mut removed = HashMap::<_, Vec<_>>::new();
    for (path, source) in current {
        if let Some(before) = old.get(path) {
            if before.package == source.package {
                matched.insert(path.as_path(), before);
            }
        } else if let Some(key) = move_key(path, source) {
            added.entry(key).or_default().push(path.as_path());
        }
    }
    for (path, source) in old {
        if !current.contains_key(path) {
            if let Some(key) = move_key(path, source) {
                removed.entry(key).or_default().push(source);
            }
        }
    }
    // Only a unique move can carry the old file's imports across directories.
    for (key, paths) in added {
        if let ([path], Some([before])) = (paths.as_slice(), removed.get(&key).map(Vec::as_slice)) {
            matched.insert(*path, *before);
        }
    }
    matched
}

fn check(
    root: &Path,
    revision: Option<&str>,
    files: Vec<PathBuf>,
    output: &mut impl Write,
) -> Result<usize> {
    let mut current = Sources::new();
    for path in if files.is_empty() { project_sources(root)? } else { files } {
        if path.is_symlink() || !path.is_file() {
            continue;
        }
        let name = path.strip_prefix(root).unwrap_or(&path);
        let text = fs::read_to_string(&path)?.replace("\r\n", "\n").replace('\r', "\n");
        current.insert(name.to_path_buf(), scan(&text));
    }
    let old = match revision {
        Some(revision) => revision_sources(root, revision)?,
        None => Sources::new(),
    };
    let previous = previous_sources(&old, &current);
    let (mut violations, mut inherited) = (0, 0);
    for (path, source) in &current {
        let mut allowance = HashMap::<&str, usize>::new();
        if let Some(before) = previous.get(path.as_path()) {
            for (name, _) in &before.violations {
                *allowance.entry(name).or_default() += 1;
            }
        }
        for (name, line) in &source.violations {
            match allowance.get_mut(name.as_str()) {
                Some(count) if *count > 0 => {
                    *count -= 1;
                    inherited += 1;
                }
                _ => {
                    writeln!(output, "{}:{line}: {name} — {}", path.display(), rule(name).expect("forbidden import"))?;
                    violations += 1;
                }
            }
        }
    }
    if revision.is_some() {
        writeln!(output, "{violations} new forbidden imports, {inherited} inherited")?;
    }
    Ok(violations)
}

pub fn run(args: &[String]) -> Result<()> {
    fn usage_error(message: impl Into<String>) -> Exit {
        Exit { code: 2, message: message.into() }
    }

    let mut revision = None;
    let mut files = Vec::new();
    let mut positional = false;
    let mut args = args.iter();
    while let Some(arg) = args.next() {
        match (positional, arg.as_str()) {
            (false, "--") => positional = true,
            (false, "--since") => {
                revision = Some(
                    args.next()
                        .filter(|arg| !arg.starts_with('-') || *arg == "-")
                        .ok_or_else(|| usage_error("--since requires REV"))?
                        .as_str(),
                );
            }
            (false, arg) if arg.starts_with("--since=") => revision = Some(&arg["--since=".len()..]),
            (false, "-h" | "--help") => {
                println!("Check Kotlin source imports against Mail's logger and test-assertion rules.\n\nUsage: mail-tools imports [--since REV] [FILES...]");
                return Ok(());
            }
            (false, arg) if arg.starts_with('-') && arg != "-" => {
                return Err(usage_error(format!("Unrecognized argument: {arg}")).into());
            }
            _ => files.push(PathBuf::from(arg)),
        }
    }
    let revision = revision.filter(|revision| !revision.is_empty());
    if revision.is_some() && !files.is_empty() {
        return Err(usage_error("--since compares the entire working tree").into());
    }
    let root = fs::canonicalize(repo_root())?;
    let violations = check(&root, revision, files, &mut std::io::stdout().lock())?;
    if violations == 0 {
        Ok(())
    } else if revision.is_some() {
        Err(Exit { code: 1, message: String::new() }.into())
    } else {
        Err(Exit { code: 1, message: format!("{violations} forbidden imports") }.into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn move_preserves_old_import_and_reports_new_import_in_each_file() -> Result<()> {
        let directory = tempfile::tempdir()?;
        let root = directory.path();
        git_output(root, &["init", "-q"])?;
        let original = root.join("feature/src/androidHostTest/kotlin/mail/ReaderTest.kt");
        fs::create_dir_all(original.parent().unwrap())?;
        let previous_text = "package mail\nimport org.junit.Assert.assertTrue\n";
        fs::write(&original, previous_text)?;
        git_output(root, &["add", "."])?;
        git_output(root, &["-c", "user.name=Fixture", "-c", "user.email=qa@example.invalid",
            "commit", "-qm", "test fixture"])?;

        let moved = root.join("android/app/src/test/java/mail/ReaderTest.kt");
        fs::create_dir_all(moved.parent().unwrap())?;
        fs::rename(original, &moved)?;

        let mut diagnostics = Vec::new();
        assert_eq!(check(root, Some("HEAD"), Vec::new(), &mut diagnostics)?, 0);
        assert!(std::str::from_utf8(&diagnostics)?.contains("1 inherited"));
        assert_eq!(check(root, None, Vec::new(), &mut Vec::new())?, 1);

        fs::write(&moved, format!("{previous_text}import org.junit.Assert.assertFalse\n"))?;
        fs::write(moved.with_file_name("OtherTest.kt"), previous_text)?;
        diagnostics.clear();
        assert_eq!(check(root, Some("HEAD"), Vec::new(), &mut diagnostics)?, 2);
        let diagnostics = std::str::from_utf8(&diagnostics)?;
        assert!(diagnostics.contains("ReaderTest.kt:3: org.junit.Assert.assertFalse"));
        assert!(diagnostics.contains("OtherTest.kt:2: org.junit.Assert.assertTrue"));
        assert!(diagnostics.contains("2 new forbidden imports, 1 inherited"));
        Ok(())
    }
}
