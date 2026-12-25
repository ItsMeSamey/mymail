//! Generate Email's Android changelog from the release notes.
use crate::{repo_root, Result};
use regex::Regex;
use serde_json::{json, Value};
use std::{borrow::Cow, env, fs, io::Read, path::{Path, PathBuf}, sync::LazyLock, time::Duration};

const APPLICATION_ID: &str = "app.smallthings.email";
pub const OUTPUT: &str = "android/app/src/release/res/raw";
const INDEX: &str = "changelog_index.json";
static BETA: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"b(\d+)\z").unwrap());
static WORDS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\d+|[a-zA-Z]+").unwrap());
static DECIMAL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\d").unwrap());
static NON_RESOURCE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[^a-z0-9]+").unwrap());
static DATE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$").unwrap());
static OCTAL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[-+]?0[0-7_]+$").unwrap());
static SEXAGESIMAL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^[-+]?(?:[1-9][0-9_]*(?::[0-5]?[0-9])+|[0-9][0-9_]*(?::[0-5]?[0-9])+\.[0-9_]*)$").unwrap()
});
const DATE_TAG: &str = "mail-tools-yaml-date";

pub fn text(value: &Value) -> Result<&str> {
    value.as_str().ok_or_else(|| "Expected a string in release notes".into())
}

pub fn array(value: &Value) -> Result<&Vec<Value>> {
    value.as_array().ok_or_else(|| "Expected a list in release notes".into())
}

pub fn release_note_group(version: &str) -> Option<&str> {
    Some(BETA.captures(version)?.get(1)?.as_str())
}

fn truth(value: &Value) -> bool {
    match value {
        Value::Null => false,
        Value::Bool(value) => *value,
        Value::Number(value) => value.as_f64() != Some(0.0),
        Value::String(value) => !value.is_empty(),
        Value::Array(value) => !value.is_empty(),
        Value::Object(value) => !value.is_empty(),
    }
}

pub fn note_applies(note: &Value, application: &str) -> bool {
    let email_only = truth(&note["email_only"]) || truth(&note["thunderbird_only"]);
    let compat_only = truth(&note["compat_only"]) || truth(&note["k9mail_only"]);
    !((email_only && application != "email") || (compat_only && application == "email"))
}

pub fn matches_group(note: &Value, group: Option<&str>) -> bool {
    let Some(group) = group else { return true };
    let expected = normalize_number(group);
    let actual = &note["group"];
    if let Some(actual) = actual.as_u64() {
        return actual.to_string() == expected;
    }
    if let Some(actual) = actual.as_bool() {
        return expected == if actual { "1" } else { "0" };
    }
    actual.as_f64().is_some_and(|n| n >= 0.0 && n.fract() == 0.0 && format!("{n:.0}") == expected)
}

pub fn to_resource_name(version: &str) -> String {
    let lowercase = version.to_lowercase();
    let normalized = NON_RESOURCE.replace_all(&lowercase, "_");
    format!("changelog_release_{}", normalized.trim_matches('_'))
}

fn expand_home(path: &str) -> PathBuf {
    if path == "~" || path.starts_with("~/") {
        if let Some(home) = env::home_dir() {
            return if path == "~" { home } else { home.join(&path[2..]) };
        }
    }
    PathBuf::from(path)
}

fn yaml_text(bytes: &[u8]) -> Result<Cow<'_, str>> {
    let Some((little, body)) = bytes.strip_prefix(&[0xff, 0xfe]).map(|body| (true, body))
        .or_else(|| bytes.strip_prefix(&[0xfe, 0xff]).map(|body| (false, body)))
    else {
        return Ok(Cow::Borrowed(std::str::from_utf8(bytes.strip_prefix(&[0xef, 0xbb, 0xbf]).unwrap_or(bytes))?));
    };
    if body.len() % 2 != 0 {
        return Err("Truncated UTF-16 release notes".into());
    }
    let units: Vec<_> = body.chunks_exact(2).map(|pair| {
        let pair = [pair[0], pair[1]];
        if little { u16::from_le_bytes(pair) } else { u16::from_be_bytes(pair) }
    }).collect();
    Ok(Cow::Owned(String::from_utf16(&units)?))
}

fn yaml_11_number(raw: &str) -> Result<Option<String>> {
    let octal = OCTAL.is_match(raw);
    if !octal && !SEXAGESIMAL.is_match(raw) {
        return Ok(None);
    }
    let negative = raw.starts_with('-');
    let magnitude = raw.trim_start_matches(['+', '-']).replace('_', "");
    let sign = if negative { "-" } else { "" };
    if octal {
        let octal = u128::from_str_radix(&magnitude, 8)?;
        return Ok(Some(format!("{sign}{octal}")));
    }
    let (integral, fractional) = magnitude.split_once('.').map_or((magnitude.as_str(), None), |(whole, fraction)| (whole, Some(fraction)));
    let whole = integral.split(':').try_fold(0u128, |accum, field| -> Result<u128> {
        let field = field.parse::<u128>()?;
        accum.checked_mul(60).and_then(|accum| accum.checked_add(field))
            .ok_or_else(|| format!("YAML sexagesimal number is too large: '{raw}'").into())
    })?;
    let mut normalized = format!("{sign}{whole}");
    if let Some(fraction) = fractional {
        normalized.push('.');
        normalized.push_str(if fraction.is_empty() { "0" } else { fraction });
    }
    Ok(Some(normalized))
}

// PyYAML applies YAML 1.1 implicit boolean, numeric and timestamp resolution. The
// serde_yaml resolver intentionally uses 1.2; restore the relevant plain
// scalar behavior without altering quoted strings or literal Markdown blocks.
fn decode_release_notes(bytes: &[u8]) -> Result<Value> {
    use serde_yaml::Value as Yaml;
    use yaml_rust2::scanner::{Scanner, TScalarStyle, Token, TokenType};

    let source = yaml_text(bytes)?;
    let offsets: Vec<_> = source.char_indices().map(|(index, _)| index)
        .chain(std::iter::once(source.len())).collect();
    let mut normalized = String::new();
    let mut copied = 0;
    let mut explicitly_tagged = false;
    for Token(mark, token) in Scanner::new(source.chars()) {
        match token {
            TokenType::Tag(_, _) => explicitly_tagged = true,
            TokenType::Anchor(_) => {}
            TokenType::Scalar(style, raw) => {
                let implicit_plain = !explicitly_tagged && style == TScalarStyle::Plain;
                explicitly_tagged = false;
                if !implicit_plain {
                    continue;
                }
                let replacement = match raw.as_str() {
                    "yes" | "Yes" | "YES" | "on" | "On" | "ON" => "true".to_owned(),
                    "no" | "No" | "NO" | "off" | "Off" | "OFF" => "false".to_owned(),
                    date if DATE.is_match(date) => {
                        if date.starts_with("0000") || chrono::NaiveDate::parse_from_str(date, "%Y-%m-%d").is_err() {
                            return Err(format!("Invalid YAML calendar date '{date}'").into());
                        }
                        // Keep the implicit value non-string until release_date
                        // is projected, as other textual fields must reject it.
                        format!("!{DATE_TAG} {date}")
                    }
                    _ => match yaml_11_number(&raw)? {
                        Some(number) => number,
                        None => continue,
                    },
                };
                let begin = *offsets.get(mark.index()).ok_or("Invalid YAML scalar offset")?;
                if begin < copied || !source[begin..].starts_with(raw.as_str()) {
                    return Err(format!("Cannot locate plain YAML scalar '{raw}'").into());
                }
                normalized.push_str(&source[copied..begin]);
                normalized.push_str(&replacement);
                copied = begin + raw.len();
            }
            _ => explicitly_tagged = false,
        }
    }
    let mut yaml: Yaml = if copied == 0 {
        serde_yaml::from_str(&source)?
    } else {
        normalized.push_str(&source[copied..]);
        serde_yaml::from_str(&normalized)?
    };
    if let Some(releases) = yaml.get_mut("release").and_then(|v| v.get_mut("releases"))
        .and_then(Yaml::as_sequence_mut)
    {
        for release in releases {
            if let Some(date) = release.get_mut("release_date") {
                if let Yaml::Tagged(tagged) = date {
                    if tagged.tag == DATE_TAG || tagged.tag == "tag:yaml.org,2002:timestamp" {
                        if let Yaml::String(text) = &tagged.value {
                            *date = Yaml::String(text.clone());
                        }
                    }
                }
            }
        }
    }
    Ok(serde_json::to_value(yaml)?)
}

pub fn load_release_notes(version: &str, repository: &str, branch: &str) -> Result<Value> {
    let (directory, filename) = match release_note_group(version) {
        Some(_) => ("android_beta", format!("{}.yml", BETA.replace(version, "beta"))),
        None => ("android_release", format!("{version}.yml")),
    };
    let local = expand_home(repository);
    let body = if local.is_dir() {
        fs::read(local.join(directory).join(filename))?
    } else {
        let url = format!("https://api.github.com/repos/{repository}/contents/{directory}/{filename}");
        let agent = ureq::AgentBuilder::new()
            .timeout(Duration::from_secs(30))
            .redirects(30)
            .build();
        let response = agent.get(&url)
            .query("ref", branch)
            .set("Accept", "application/vnd.github.v3.raw")
            .call()
            .map_err(|error| format!("Could not read release notes from GitHub: {error}"))?;
        let mut bytes = Vec::new();
        response.into_reader().read_to_end(&mut bytes)?;
        bytes
    };
    decode_release_notes(&body)
}

fn change_type(tag: &str) -> &'static str {
    let tag = tag.to_lowercase();
    if tag.starts_with("fixed") {
        "fixed"
    } else if ["added", "new", "support"].into_iter().any(|prefix| tag.starts_with(prefix)) {
        "new"
    } else {
        "changed"
    }
}

pub fn extract_release(version: &str, code: i64, application: &str, contents: &Value) -> Result<Value> {
    let release = array(&contents["release"]["releases"])?.iter()
        .find(|release| release["version"].as_str() == Some(version))
        .ok_or_else(|| format!("Version '{version}' not found"))?;
    let group = release_note_group(version);
    let mut notes = Vec::new();
    for note in array(&contents["notes"])? {
        if !matches_group(note, group) || !note_applies(note, application) {
            continue;
        }
        let entry_text = note.get("note").map(text).transpose()?.unwrap_or_default().trim();
        if entry_text.is_empty() {
            continue;
        }
        let kind = change_type(note.get("tag").map(text).transpose()?.unwrap_or("changed"));
        let mut entry = json!({"type": kind, "text": entry_text, "source": "thunderbird-notes"});
        if let Some(issues) = note.get("issues") {
            entry["issues"] = issues.clone();
        }
        notes.push(entry);
    }
    let date = release.get("release_date").ok_or("Release date missing")?;
    let date = date.as_str().map(ToOwned::to_owned).unwrap_or_else(|| date.to_string());
    Ok(json!({"schemaVersion": 1, "version": version, "versioncode": code, "date": date, "notes": notes}))
}

// Decimal blocks are ordered by digit, even where several blocks are contiguous.
fn normalize_number(token: &str) -> String {
    let mut out = String::new();
    for ch in token.chars() {
        if ch.is_ascii_digit() {
            out.push(ch);
        } else {
            let point = ch as u32;
            let mut base = point;
            while char::from_u32(base - 1).is_some_and(|prev| DECIMAL.is_match(prev.encode_utf8(&mut [0; 4]))) {
                base -= 1;
            }
            out.push(char::from(b'0' + ((point - base) % 10) as u8));
        }
    }
    let stripped = out.trim_start_matches('0');
    if stripped.is_empty() { "0".into() } else { stripped.into() }
}

#[derive(PartialOrd, Ord, PartialEq, Eq)]
enum VersionPart {
    Text(String),
    Number(usize, String),
}

fn version_key(version: &str) -> Vec<VersionPart> {
    WORDS.find_iter(version).map(|m| {
        let part = m.as_str();
        if part.as_bytes()[0].is_ascii_alphabetic() {
            VersionPart::Text(part.to_ascii_lowercase())
        } else {
            let value = normalize_number(part);
            VersionPart::Number(value.len(), value)
        }
    }).chain(std::iter::once(VersionPart::Number(1, "0".into()))).collect()
}

pub fn load_existing_index(output: &Path) -> Result<Value> {
    let path = output.join(INDEX);
    if path.exists() {
        Ok(serde_json::from_slice(&fs::read(path)?)?)
    } else {
        Ok(json!({"schemaVersion": 1, "releases": []}))
    }
}

pub fn update_index(mut index: Value, release: &Value, resource: &str) -> Result<Value> {
    let mut entries = Vec::new();
    for entry in array(&index["releases"])? {
        let version = text(&entry["version"])?;
        if entry["version"] != release["version"] {
            entries.push((version_key(version), entry.clone()));
        }
    }
    entries.push((version_key(text(&release["version"])?), json!({
        "version": release["version"], "versioncode": release["versioncode"],
        "date": release["date"], "resourceName": resource,
    })));
    entries.sort_by(|left, right| right.0.cmp(&left.0));
    index["releases"] = Value::Array(entries.into_iter().map(|(_, entry)| entry).collect());
    Ok(index)
}

fn validate_json(data: &Value, schema: &Path, description: &str) -> Result<()> {
    let schema = serde_json::from_slice(&fs::read(schema)?)?;
    let validator = jsonschema::JSONSchema::options()
        .with_draft(jsonschema::Draft::Draft202012)
        .should_validate_formats(false)
        .compile(&schema)
        .map_err(|error| error.to_string())?;
    if let Err(errors) = validator.validate(data) {
        let mut errors: Vec<_> = errors.map(|error| {
            let pointer = error.instance_path.to_string();
            let path = pointer.strip_prefix('/').unwrap_or(&pointer).replace("~1", "/").replace("~0", "~");
            (path, error.to_string())
        }).collect();
        errors.sort_by(|left, right| left.0.cmp(&right.0));
        let entries: Vec<_> = errors.iter().map(|(path, error)| {
            let path = if path.is_empty() { "<root>" } else { path };
            format!("{path}: {error}")
        }).collect();
        return Err(format!("{description} failed schema validation:\n{}", entries.join("\n")).into());
    }
    Ok(())
}

pub fn prepare(root: &Path, output: &Path, version: &str, code: i64, contents: &Value) -> Result<(Value, Value, String)> {
    let schemas = root.join("schemas");
    let release = extract_release(version, code, "email", contents)?;
    validate_json(&release, &schemas.join("changelog-release.schema.json"), &format!("Release {version}"))?;
    let resource = to_resource_name(version);
    let index = update_index(load_existing_index(output)?, &release, &resource)?;
    validate_json(&index, &schemas.join("changelog-index.schema.json"), "Changelog index")?;
    Ok((release, index, resource))
}

fn write_json(path: &Path, value: &Value) -> Result<()> {
    let mut bytes = serde_json::to_vec_pretty(value)?;
    bytes.push(b'\n');
    Ok(fs::write(path, bytes)?)
}

pub fn write_files(output: &Path, release: &Value, index: &Value, resource: &str) -> Result<()> {
    fs::create_dir_all(output)?;
    write_json(&output.join(format!("{resource}.json")), release)?;
    write_json(&output.join(INDEX), index)
}

pub struct Args {
    pub repository: String,
    pub branch: String,
    pub positional: Vec<String>,
    pub print_only: bool,
    pub overwrite: bool,
}

pub fn parse(args: &[String], render: bool) -> Result<Option<Args>> {
    let mut parsed = Args {
        repository: "email/email-notes".into(), branch: "master".into(), positional: vec![],
        print_only: false, overwrite: false,
    };
    let mut args = args.iter();
    let mut flags = true;
    while let Some(arg) = args.next() {
        if flags && arg == "--" {
            flags = false;
            continue;
        }
        if !flags || !arg.starts_with('-') || arg.parse::<i64>().is_ok() {
            parsed.positional.push(arg.clone());
            continue;
        }
        let (flag, value) = arg.split_once('=').map_or((arg.as_str(), None), |(key, value)| (key, Some(value)));
        match flag {
            "-h" | "--help" if value.is_none() => {
                if render {
                    println!("Usage: mail-tools render-notes [--print] [--overwrite] [-r REPOSITORY] [-b BRANCH] APPLICATIONID VERSION [VERSIONCODE] [LONGFORM_FILE]");
                } else {
                    println!("Usage: mail-tools changelog [-r REPOSITORY] [-b BRANCH] APPLICATIONID VERSION VERSIONCODE");
                }
                return Ok(None);
            }
            "--print" | "-p" if render && value.is_none() => parsed.print_only = true,
            "--overwrite" if render && value.is_none() => parsed.overwrite = true,
            "-r" | "--repository" | "-b" | "--branch" => {
                let value = value.or_else(|| args.next().map(String::as_str).filter(|value| !value.starts_with('-')))
                    .ok_or_else(|| format!("{flag} requires an argument"))?;
                if matches!(flag, "-r" | "--repository") {
                    parsed.repository = value.into();
                } else {
                    parsed.branch = value.into();
                }
            }
            _ => return Err(format!("Unrecognized argument '{arg}'").into()),
        }
    }
    let count = parsed.positional.len();
    if (!render && count != 3) || (render && !(2..=4).contains(&count)) {
        return Err("Incorrect number of release-note arguments (see --help)".into());
    }
    if parsed.positional[0] != APPLICATION_ID {
        return Err(format!("Unsupported application ID: {}", parsed.positional[0]).into());
    }
    Ok(Some(parsed))
}

fn generate(root: &Path, args: &Args) -> Result<String> {
    let output = root.join(OUTPUT);
    let version = &args.positional[1];
    let code = args.positional[2].trim().parse()?;
    let contents = load_release_notes(version, &args.repository, &args.branch)?;
    let (release, index, resource) = prepare(root, &output, version, code, &contents)?;
    write_files(&output, &release, &index, &resource)?;
    Ok(resource)
}

pub fn run(args: &[String]) -> Result<()> {
    if let Some(args) = parse(args, false)? {
        let resource = generate(&repo_root(), &args)?;
        println!("Generated {resource}.json and updated changelog_index.json");
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOTES: &str = r#"
release:
  releases:
    - {version: 25.0b1, release_date: 2026-10-01}
    - {version: 25.0b2, release_date: 2026-10-08}
notes:
  - {group: 1, tag: new, note: First beta}
  - {group: 2, tag: fixed, note: Second beta, issues: [123]}
  - {group: 2, tag: fixed, note: Compatibility only, k9mail_only: true}
"#;

    fn index() -> Value {
        json!({"schemaVersion": 1, "releases": []})
    }

    fn release(version: &str, code: i64, date: &str) -> Value {
        json!({"version": version, "versioncode": code, "date": date})
    }

    fn add(index: Value, version: &str, code: i64, date: &str) -> Value {
        update_index(index, &release(version, code, date), &to_resource_name(version)).unwrap()
    }

    fn versions(index: &Value) -> Vec<&str> {
        array(&index["releases"]).unwrap().iter().map(|entry| text(&entry["version"]).unwrap()).collect()
    }

    fn read(path: &Path) -> Value {
        serde_json::from_slice(&fs::read(path).unwrap()).unwrap()
    }

    #[test]
    fn generation_orders_versions_not_dates() {
        let index = add(index(), "6.711", 37011, "2023-10-04");
        let index = add(index, "6.603", 36003, "2023-10-12");
        let index = add(index, "6.712", 37012, "2023-11-30");
        assert_eq!(versions(&index), ["6.712", "6.711", "6.603"]);
    }

    #[test]
    fn final_follows_release_candidates_and_betas_sort_numerically() {
        let index = ["5.200-RC2", "5.200", "5.200-RC1", "10.0b9", "10.0b10"]
            .into_iter().fold(index(), |index, version| add(index, version, 1, "2025-01-01"));
        assert_eq!(versions(&index), ["10.0b10", "10.0b9", "5.200", "5.200-RC2", "5.200-RC1"]);
    }

    #[test]
    fn beta_generation_filters_groups_and_preserves_other_index_entries() {
        let dir = tempfile::tempdir().unwrap();
        let output = dir.path();
        let root = repo_root();
        let contents = decode_release_notes(NOTES.as_bytes()).unwrap();
        let previous = add(index(), "24.0b2", 60, "2026-09-14");
        write_json(&output.join(INDEX), &previous).unwrap();
        for version in ["25.0b1", "25.0b2"] {
            let (release, index, resource) = prepare(&root, output, version, 61, &contents).unwrap();
            write_files(output, &release, &index, &resource).unwrap();
        }
        let first = read(&output.join("changelog_release_25_0b1.json"));
        let second = read(&output.join("changelog_release_25_0b2.json"));
        assert_eq!(first["notes"][0]["text"], "First beta");
        assert_eq!(second["notes"][0]["issues"], json!([123]));
        assert_eq!(array(&second["notes"]).unwrap().len(), 1);
        assert_eq!(versions(&read(&output.join(INDEX))), ["25.0b2", "25.0b1", "24.0b2"]);
        for filename in ["changelog_release_25_0b2.json", INDEX] {
            assert!(fs::read(output.join(filename)).unwrap().ends_with(b"\n"));
        }
    }

    #[test]
    fn generation_entry_point_preserves_previous_releases() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        fs::create_dir(root.join("schemas")).unwrap();
        for schema in ["changelog-index.schema.json", "changelog-release.schema.json"] {
            fs::copy(repo_root().join("schemas").join(schema), root.join("schemas").join(schema)).unwrap();
        }
        let source = root.join("notes");
        fs::create_dir_all(source.join("android_beta")).unwrap();
        fs::write(source.join("android_beta/25.0beta.yml"), NOTES).unwrap();
        let output = root.join(OUTPUT);
        fs::create_dir_all(&output).unwrap();
        let existing = add(index(), "25.0b1", 60, "2026-10-01");
        write_json(&output.join(INDEX), &existing).unwrap();
        let prior = output.join("changelog_release_25_0b1.json");
        let old = b"{\"schemaVersion\":1,\"version\":\"25.0b1\",\"versioncode\":60,\"date\":\"2026-10-01\",\"notes\":[{\"type\":\"new\",\"text\":\"First beta\"}]}\n";
        fs::write(&prior, old).unwrap();
        let args = parse(&[
            APPLICATION_ID.into(), "25.0b2".into(), "61".into(),
            "-r".into(), source.to_string_lossy().into_owned(),
        ], false).unwrap().unwrap();
        generate(root, &args).unwrap();
        let new = read(&output.join(INDEX));
        assert_eq!(versions(&new), ["25.0b2", "25.0b1"]);
        assert_eq!(new["releases"][0]["versioncode"], 61);
        assert_eq!(new["releases"][1], existing["releases"][0]);
        assert_eq!(fs::read(prior).unwrap(), old);
        let second = output.join("changelog_release_25_0b2.json");
        assert_eq!(read(&second)["notes"], json!([{"text": "Second beta", "type": "fixed", "source": "thunderbird-notes", "issues": [123]}]));
        assert!(fs::read(second).unwrap().ends_with(b"\n"));
        assert!(fs::read(output.join(INDEX)).unwrap().ends_with(b"\n"));
    }

    #[test]
    fn plain_yaml_11_flags_and_calendar_dates_preserve_quoted_text() {
        let input = r#"
# Non-ASCII prefix verifies that scalar markers are translated to byte offsets.
# é🦋
release:
  releases:
    - {version: "6.1", release_date: 2026-10-08}
notes:
  - {tag: new, note: "on", compat_only: Off}
  - {tag: fixed, note: Hidden, k9mail_only: YES}
  - {tag: changed, note: Hidden too, compat_only: "off"}
  - {tag: fixed, note: Another, compat_only: &visible No}
  - {tag: fixed, note: Alias, compat_only: *visible}
  - tag: changed
    note: |
      no
      yes
"#;
        let contents = decode_release_notes(input.as_bytes()).unwrap();
        let result = extract_release("6.1", 61, "email", &contents).unwrap();
        assert_eq!(result["date"], "2026-10-08");
        let notes = array(&result["notes"]).unwrap();
        assert_eq!(notes.iter().map(|note| text(&note["text"]).unwrap()).collect::<Vec<_>>(),
            ["on", "Another", "Alias", "no\nyes"]);
        assert!(decode_release_notes(input.replace("2026-10-08", "2026-02-30").as_bytes()).is_err());
        let quoted = input.replace("2026-10-08", "\"2026-02-30\"");
        let contents = decode_release_notes(quoted.as_bytes()).unwrap();
        assert_eq!(extract_release("6.1", 61, "email", &contents).unwrap()["date"], "2026-02-30");
        let date_in_note = input.replace("note: \"on\"", "note: 2026-10-08");
        let contents = decode_release_notes(date_in_note.as_bytes()).unwrap();
        assert!(extract_release("6.1", 61, "email", &contents).is_err());
    }

    #[test]
    fn plain_yaml_11_numbers_select_beta_groups_and_utf16_boms_decode() {
        let input = r#"
release:
  releases:
    - {version: "6.1b8", release_date: 2026-10-08}
    - {version: "6.1b60", release_date: 2026-10-08}
    - {version: "6.1b61", release_date: 2026-10-08}
notes:
  - {group: 010, tag: new, note: "Octal 🦋", issues: [+011, 1:1]}
  - {group: 1:00, tag: new, note: Sexagesimal integer}
  - {group: 1:01.0, tag: new, note: Sexagesimal float}
  - {group: '010', tag: new, note: Excluded quoted octal}
  - {group: "1:00", tag: new, note: Excluded quoted sexagesimal integer}
  - {group: '1:01.0', tag: new, note: Excluded quoted sexagesimal float}
"#;
        let baseline = decode_release_notes(input.as_bytes()).unwrap();
        for (version, expected) in [
            ("6.1b8", "Octal 🦋"),
            ("6.1b60", "Sexagesimal integer"),
            ("6.1b61", "Sexagesimal float"),
        ] {
            let result = extract_release(version, 61, "email", &baseline).unwrap();
            let notes = array(&result["notes"]).unwrap();
            assert_eq!(notes.len(), 1);
            assert_eq!(notes[0]["text"], expected);
        }
        assert_eq!(baseline["notes"][0]["issues"], json!([9, 61]));
        for little in [true, false] {
            let mut utf16 = if little { vec![0xff, 0xfe] } else { vec![0xfe, 0xff] };
            for unit in input.encode_utf16() {
                utf16.extend(if little { unit.to_le_bytes() } else { unit.to_be_bytes() });
            }
            assert_eq!(decode_release_notes(&utf16).unwrap(), baseline);
            utf16.push(0);
            assert!(decode_release_notes(&utf16).is_err());
        }
    }
}
