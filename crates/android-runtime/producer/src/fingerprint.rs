//! Snapshot Mail's working-tree inputs and verify the registered native release.
use crate::{packaged, runtime_dir, source, Result};
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::{Component, Path, PathBuf};

const RUNTIME: &str = "crates/android-runtime";
const PRUNED: &[&str] = &[
    ".git", ".gradle", ".kotlin", ".idea", ".cxx", ".externalNativeBuild", ".signing",
    "build", "target", "out", "node_modules", "__pycache__", ".tmp",
];
const ROOT_EXCLUDED: &[&str] = &["docs", "doc", ".github", ".vscode", "screenshots"];
const ROOT_FILES: &[&str] = &[
    "gradlew", "gradlew.bat", "gradle.properties", "settings.gradle.kts", "build.gradle.kts",
    "LICENSE", "NOTICE", ".gitmodules",
];
const BUILD_NAMES: &[&str] = &[
    "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
    "gradle.properties",
];
const TEST_SETS: &[&str] = &[
    "test", "commonTest", "jvmTest", "androidHostTest", "androidUnitTest", "testFixtures",
];
const DEVICE_SETS: &[&str] = &["androidTest", "androidDeviceTest"];

fn category(relative: &Path) -> Option<&'static str> {
    let parts: Vec<_> = relative
        .components()
        .filter_map(|part| match part {
            Component::Normal(name) => Some(name.to_str().unwrap_or_default()),
            _ => None,
        })
        .collect();
    // This Markdown file is compiled by mail-pii via include_str!.
    if relative == Path::new("crates/mail-pii/tests/contracts.md") {
        return Some("production");
    }
    let first = *parts.first()?;
    let last = *parts.last()?;
    let extension = relative.extension().and_then(|ext| ext.to_str()).unwrap_or_default();
    if ROOT_EXCLUDED.contains(&first)
        || matches!(extension, "md" | "rst" | "adoc")
            && !parts.iter().any(|part| matches!(*part, "assets" | "res" | "resources"))
    {
        return None;
    }
    if parts.starts_with(&["crates", "android-runtime"]) {
        return Some("native_ui");
    }
    if first == "crates" {
        return Some("production");
    }
    if first == "tools" && matches!(parts.get(1).copied(), Some("qa" | "reader-qa")) {
        return Some("instrumentation");
    }
    if let Some(pos) = parts.iter().position(|part| *part == "src") {
        let source_set = parts.get(pos + 1).copied().unwrap_or_default();
        if DEVICE_SETS.contains(&source_set) || source_set.ends_with("AndroidTest") {
            return Some("instrumentation");
        }
        if TEST_SETS.contains(&source_set) || source_set.ends_with("UnitTest") {
            return Some("unit_test");
        }
        return Some("production");
    }
    if matches!(first, "gradle" | "config" | "tools" | "third_party") {
        return (extension != "md").then_some("build_config");
    }
    if BUILD_NAMES.contains(&last)
        || matches!(extension, "pro" | "rules")
        || parts.len() == 1 && ROOT_FILES.contains(&last)
    {
        return Some("build_config");
    }
    None
}

// Python's compact UTF-8 JSON digest sorts keys at every depth.
fn sorted(value: Value) -> Value {
    match value {
        Value::Object(map) => {
            let entries: BTreeMap<_, _> = map.into_iter().collect();
            Value::Object(entries.into_iter().map(|(k, v)| (k, sorted(v))).collect())
        }
        Value::Array(values) => Value::Array(values.into_iter().map(sorted).collect()),
        value => value,
    }
}

fn digest(value: Value) -> Result<String> {
    let encoded = serde_json::to_vec(&sorted(value))?;
    Ok(format!("{:x}", Sha256::digest(encoded)))
}

// The report uses Python json.dumps' default ASCII escaping; the digest does not.
fn ascii_json(encoded: &str) -> String {
    let mut output = String::with_capacity(encoded.len());
    for ch in encoded.chars() {
        if ch < '\u{007f}' {
            output.push(ch);
        } else {
            for unit in ch.encode_utf16(&mut [0; 2]) {
                write!(&mut output, "\\u{:04x}", *unit).expect("writing to String cannot fail");
            }
        }
    }
    output
}

fn read_json(path: &Path) -> Result<Value> {
    Ok(serde_json::from_slice(&fs::read(path)?)?)
}

fn obj(value: &Value) -> Result<&Map<String, Value>> {
    value.as_object().ok_or_else(|| "Expected a JSON object".into())
}

fn list(value: &Value) -> Result<&[Value]> {
    value.as_array().map(Vec::as_slice).ok_or_else(|| "Expected a JSON array".into())
}

fn string(value: &Value) -> Result<&str> {
    value.as_str().ok_or_else(|| "Expected a JSON string".into())
}

fn lower_hex(value: &str, len: usize) -> bool {
    value.len() == len
        && value.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

// Match Python str.splitlines(), including bare CR and Unicode line breaks.
fn rule_lines(value: &str) -> BTreeSet<&str> {
    value
        .split_terminator([
            '\n', '\r', '\u{000b}', '\u{000c}', '\u{001c}', '\u{001d}', '\u{001e}',
            '\u{0085}', '\u{2028}', '\u{2029}',
        ])
        .collect()
}

#[derive(Default)]
struct Options {
    output: Option<PathBuf>,
    compare: Option<PathBuf>,
    sdk: Option<PathBuf>,
    engine: Option<PathBuf>,
    distribution: Option<PathBuf>,
    host: Option<PathBuf>,
}

fn native_provenance(root: &Path, opts: &Options) -> Result<Value> {
    let runtime = root.join(RUNTIME);
    let release = read_json(&runtime.join("artifacts.json"))?;
    let registry = read_json(&runtime.join("components.json"))?;
    let mut repositories = Map::new();
    let mut checkouts = BTreeMap::new();
    for (project, manifest, checkout) in [
        ("native-ui-components", "source.json", &opts.sdk),
        ("native-ui", "engine.json", &opts.engine),
    ] {
        let pin = read_json(&runtime.join(manifest))?;
        let commit = string(&pin["commit"])?;
        if string(&pin["repository"])? != format!("https://github.com/SmallThingz/{project}.git")
            || !lower_hex(commit, 40)
        {
            return Err(format!("Invalid registered {project} source").into());
        }
        if let Some(checkout) = checkout {
            checkouts.insert(project, source::verified(checkout.clone(), commit)?);
        }
        repositories.insert(project.to_owned(), pin);
    }

    let inputs = obj(&release["inputs"])?;
    packaged::require_producer_inputs(inputs.iter().map(|(name, hash)| (name.as_str(), hash.as_str().unwrap_or_default())))?;
    if ["source.json", "engine.json", "components.json", "Cargo.lock"]
        .iter()
        .any(|name| !inputs.contains_key(&format!("{RUNTIME}/{name}")))
    {
        return Err("Incomplete registered native input set".into());
    }
    for (path, checksum) in inputs {
        packaged::verified(&root.join(path), string(checksum)?)?;
    }
    let proguard = fs::read_to_string(root.join("android/app/proguard-rules.pro"))?;
    let normalized = proguard.replace("\r\n", "\n");
    let rules = rule_lines(&normalized);
    for rule in list(&release["keep"])? {
        if !rules.contains(string(rule)?) {
            return Err("Missing native runtime shrinker rule".into());
        }
    }
    let available = obj(&registry)?;
    for component in list(&release["components"])? {
        if !available.contains_key(string(component)?) {
            return Err("Unknown native runtime component".into());
        }
    }
    let android = obj(&release["android"])?;
    if android.len() != 4
        || ["armeabi-v7a", "arm64-v8a", "x86", "x86_64"]
            .iter()
            .any(|abi| !android.contains_key(*abi))
    {
        return Err("Incomplete registered Android ABI set".into());
    }
    for checksum in android.values().chain(std::iter::once(&release["linuxX86_64"])) {
        if !lower_hex(string(checksum)?, 64) {
            return Err("Invalid native library SHA-256".into());
        }
    }
    let bindings = obj(&release["bindings"])?;
    if let Some(sdk) = &opts.sdk {
        for binding in bindings.values() {
            packaged::verified(
                &sdk.join(string(&binding["source"])?),
                string(&binding["sha256"])?,
            )?;
        }
    }
    for (path, entry) in obj(&release["legal"])? {
        let project = entry.get("repository").map(string).transpose()?.unwrap_or("native-ui-components");
        let checksum = string(&entry["sha256"])?;
        if let Some(checkout) = checkouts.get(project) {
            packaged::verified(&checkout.join(path), checksum)?;
        }
        if let Some(existing) = entry.get("existing") {
            packaged::verified(&root.join(string(existing)?), checksum)?;
        }
    }
    if let Some(host) = &opts.host {
        packaged::verified(host, string(&release["linuxX86_64"])?)?;
    }
    if let Some(distribution) = &opts.distribution {
        for (abi, checksum) in android {
            packaged::verified(&distribution.join(abi).join(packaged::LIBRARY), string(checksum)?)?;
        }
    }
    Ok(json!({
        "repositories": repositories,
        "components": release["components"],
        "android_sha256": android,
        "linux_x86_64_sha256": release["linuxX86_64"],
        "registered_bindings": bindings.len(),
        "verified_checkouts": checkouts.keys().collect::<Vec<_>>(),
        "verified_android_libraries": if opts.distribution.is_some() { android.len() } else { 0 },
        "verified_host_library": opts.host.is_some(),
    }))
}

fn scan(root: &Path, current: &Path, entries: &mut BTreeMap<String, Value>) -> Result<()> {
    // os.walk's default ignores directories it cannot open and does not follow directory symlinks.
    let Ok(children) = fs::read_dir(current) else {
        return Ok(());
    };
    for child in children {
        let child = child?;
        let path = child.path();
        let file_type = child.file_type()?;
        if file_type.is_dir() {
            let name = child.file_name();
            let name = name.to_str().unwrap_or_default();
            if !PRUNED.contains(&name) && !(current == root && ROOT_EXCLUDED.contains(&name)) {
                scan(root, &path, entries)?;
            }
            continue;
        }
        let relative = path.strip_prefix(root)?;
        let Some(group) = category(relative) else {
            continue;
        };
        if !path.is_file() {
            continue;
        }
        let name = relative.to_str().ok_or("Non-UTF-8 fingerprint path")?;
        let data = fs::read(&path)?;
        entries.insert(name.to_owned(), json!({
            "path": name,
            "group": group,
            "bytes": data.len(),
            "sha256": format!("{:x}", Sha256::digest(&data)),
            "executable": fs::metadata(&path)?.permissions().mode() & 0o111 != 0,
        }));
    }
    Ok(())
}

fn snapshot(root: &Path, opts: &Options) -> Result<Value> {
    let provenance = native_provenance(root, opts)?;
    let mut entries = BTreeMap::new();
    scan(root, root, &mut entries)?;
    let entries: Vec<_> = entries.into_values().collect();
    let mut selections: BTreeMap<&str, Vec<&Value>> = BTreeMap::new();
    let mut production = Vec::new();
    for entry in &entries {
        let group = string(&entry["group"])?;
        selections.entry(group).or_default().push(entry);
        if !matches!(group, "unit_test" | "instrumentation") {
            production.push(entry);
        }
    }
    let mut groups = Map::new();
    for (group, selection) in selections {
        groups.insert(group.to_owned(), json!({
            "files": selection.len(),
            "sha256": digest(serde_json::to_value(selection)?)?,
        }));
    }
    Ok(json!({
        "schema": 2,
        "policy": "working-tree inputs including untracked files; outputs/docs/signing excluded",
        "native_ui": provenance,
        "production_sha256": digest(serde_json::to_value(production)?)?,
        "all_inputs_sha256": digest(serde_json::to_value(&entries)?)?,
        "groups": groups,
        "files": entries,
        "limits": "Source/config identity, not a claim of hermetic toolchain or dependency reproducibility.",
    }))
}

fn file_index(snapshot: &Value) -> Result<BTreeMap<&str, &Value>> {
    list(&snapshot["files"])?
        .iter()
        .map(|entry| Ok((string(&entry["path"])?, entry)))
        .collect()
}

fn compare(current: &Value, previous: &Value) -> Result<Value> {
    let previous_production = previous
        .get("production_sha256")
        .ok_or("Previous fingerprint is missing production_sha256")?;
    let old = file_index(previous)?;
    let new = file_index(current)?;
    let paths: BTreeSet<_> = old.keys().chain(new.keys()).copied().collect();
    let changed: Vec<_> = paths.into_iter().filter(|path| old.get(path) != new.get(path)).collect();
    Ok(json!({
        "production_stable": previous_production == &current["production_sha256"],
        "all_inputs_stable": changed.is_empty(),
        "changed_paths": changed,
    }))
}

pub fn run(args: &[String]) -> Result<()> {
    let mut opts = Options::default();
    let mut args = args.iter();
    while let Some(arg) = args.next() {
        let (flag, inline) = match arg.split_once('=') {
            Some((flag, value)) => (flag, Some(value)),
            None => (arg.as_str(), None),
        };
        let destination = match flag {
            "-h" | "--help" => {
                println!("Usage: mail-native-producer fingerprint --output FILE [--compare FILE] \
                    [--native-ui-dir DIR] [--native-ui-components-dir DIR] \
                    [--native-distribution DIR] [--native-host FILE]");
                return Ok(());
            }
            "--output" => &mut opts.output,
            "--compare" => &mut opts.compare,
            "--native-ui-dir" => &mut opts.engine,
            "--native-ui-components-dir" => &mut opts.sdk,
            "--native-distribution" => &mut opts.distribution,
            "--native-host" => &mut opts.host,
            _ => return Err(format!("Unknown fingerprint option: {flag}").into()),
        };
        let value = inline
            .or_else(|| args.next().map(String::as_str).filter(|value| !value.starts_with('-')))
            .ok_or_else(|| format!("{flag} requires a path"))?;
        *destination = Some(PathBuf::from(value));
    }
    let output = opts.output.as_ref().ok_or("--output is required")?;
    let runtime = runtime_dir();
    let root = runtime.parent().and_then(Path::parent).ok_or("Missing Mail source root")?;
    let mut result = snapshot(root, &opts)?;
    if let Some(previous) = &opts.compare {
        let comparison = compare(&result, &read_json(previous)?)?;
        result["comparison"] = comparison;
    }

    if let Some(parent) = output.parent().filter(|path| !path.as_os_str().is_empty()) {
        fs::create_dir_all(parent)?;
    }
    let mut result = sorted(result);
    let mut encoded = ascii_json(&serde_json::to_string_pretty(&result)?);
    encoded.push('\n');
    fs::write(output, encoded)?;
    let summary = result.as_object_mut().ok_or("Expected fingerprint summary")?;
    summary.remove("files");
    summary.remove("limits");
    println!("{}", ascii_json(&serde_json::to_string(summary)?));
    Ok(())
}

#[cfg(test)]
#[path = "fingerprint_tests.rs"]
mod tests;
