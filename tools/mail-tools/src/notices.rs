//! Compare exact runtime dependency legal texts against source assets and an optional APK.

use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, File};
use std::io::{self, Cursor, Read, Seek};
use std::path::{Path, PathBuf};

use regex::Regex;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use zip::{read::OwnedZipFileEntry, result::ZipError, ZipReadOptions};
use crate::archive::{central_name, records};

use crate::{Exit, Result, repo_root};

const HELP: &str = "Compare selected runtime dependencies' exact legal texts with app assets or a real APK.\n\nUsage: mail-tools notices --inventory PATH [--apk PATH] --report PATH";

type TextPaths = BTreeMap<String, Vec<String>>;

fn sha(data: &[u8]) -> String {
    format!("{:x}", Sha256::digest(data))
}

fn file_sha(mut file: File) -> io::Result<String> {
    let mut digest = Sha256::new();
    let mut buffer = [0; 64 * 1024];
    loop {
        match file.read(&mut buffer) {
            Ok(0) => break,
            Ok(count) => digest.update(&buffer[..count]),
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error),
        }
    }
    Ok(format!("{:x}", digest.finalize()))
}

fn legal_entries<R: Read + Seek>(
    reader: R,
    legal_name: &Regex,
    prefix: &str,
    record: &mut impl FnMut(String, Vec<u8>),
) -> std::result::Result<(), ZipError> {
    // Python iterates namelist(), then resolves each name to its final entry.
    let mut archive = records(reader)?;
    let files = archive.files()?;
    let mut names = Vec::new();
    let mut latest = BTreeMap::<String, OwnedZipFileEntry>::new();
    while let Some(entry) = files.next().transpose()? {
        let name = central_name(files.reader_mut(), entry.central_header_start())?;
        latest.insert(name.clone(), entry.into());
        names.push(name);
    }
    for name in names {
        if name.ends_with('/') {
            continue;
        }
        let mut read = |data: &mut Vec<u8>| {
            latest[&name].as_ref().with_reader(files.reader_mut(), ZipReadOptions::new())?
                .read_to_end(data)?;
            Ok::<(), ZipError>(())
        };
        let mut data = Vec::new();
        if name.ends_with(".jar") {
            let prefix = format!("{prefix}{name}!");
            let result = (|| {
                read(&mut data)?;
                legal_entries(Cursor::new(data), legal_name, &prefix, record)
            })();
            match result {
                Ok(()) | Err(ZipError::InvalidArchive(_)) => {}
                // Only nested JARs tolerate checksum failures.
                Err(ZipError::Io(error)) if error.to_string() == "Invalid checksum" => {}
                Err(error) => return Err(error),
            }
        } else if legal_name.is_match(name.rsplit('/').next().unwrap_or(""))
            && !matches!(Path::new(&name).extension().and_then(|ext| ext.to_str()),
                Some("class" | "dex" | "so" | "kotlin_module"))
        {
            read(&mut data)?;
            if !data.contains(&0) {
                record(format!("{prefix}{name}"), data);
            }
        }
    }
    Ok(())
}

fn source_texts(root: &Path, dir: &Path, output: &mut TextPaths) -> Result<()> {
    let entries = match fs::read_dir(dir) {
        Ok(entries) => entries,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(error.into()),
    };
    for entry in entries {
        let entry = entry?;
        let path = entry.path();
        if entry.file_type()?.is_dir() {
            source_texts(root, &path, output)?;
        } else if path.is_file() {
            output.entry(file_sha(File::open(&path)?)?).or_default()
                .push(path.strip_prefix(root)?.display().to_string());
        }
    }
    Ok(())
}

fn paths_for(paths: &TextPaths, digest: &str) -> Value {
    json!(paths.get(digest).map(Vec::as_slice).unwrap_or_default())
}

fn required_string<'a>(value: &'a Value, key: &str) -> Result<&'a str> {
    value[key].as_str().ok_or_else(|| format!("Missing or invalid {key}").into())
}

fn field_paths(record: &mut Value, digest: &str, source: &TextPaths, apk: Option<&TextPaths>) {
    record["source_assets"] = paths_for(source, digest);
    record["apk_entries"] = apk.map_or(Value::Null, |paths| paths_for(paths, digest));
}

fn python_truth(value: &Value) -> bool {
    match value {
        Value::Null => false,
        Value::Bool(value) => *value,
        Value::Number(value) => value.as_f64().is_some_and(|value| value != 0.0),
        Value::String(value) => !value.is_empty(),
        Value::Array(value) => !value.is_empty(),
        Value::Object(value) => !value.is_empty(),
    }
}

fn usage_error(detail: String) -> Exit {
    Exit { code: 2, message: format!("{detail}\n{HELP}") }
}

pub fn run(args: &[String]) -> Result<()> {
    let mut inventory_path = None;
    let mut apk_path = None;
    let mut report_path = None;
    let mut args = args.iter().peekable();
    while let Some(arg) = args.next() {
        let (name, inline) = arg.split_once('=').map_or((arg.as_str(), None), |(a, b)| (a, Some(b)));
        let slot = match name {
            "-h" | "--help" if inline.is_none() => {
                println!("{HELP}");
                return Ok(());
            }
            "--inventory" => &mut inventory_path,
            "--apk" => &mut apk_path,
            "--report" => &mut report_path,
            _ => return Err(usage_error(format!("Unrecognized argument: {arg}")).into()),
        };
        let value = match inline {
            Some(value) => value,
            None => args.next_if(|next| !next.starts_with('-')).map(String::as_str)
                .ok_or_else(|| usage_error(format!("{name} requires a path")))?,
        };
        *slot = Some(PathBuf::from(value));
    }
    let inventory_path = inventory_path.ok_or_else(|| usage_error("Missing --inventory".into()))?;
    let report_path = report_path.ok_or_else(|| usage_error("Missing --report".into()))?;
    let inventory: Value = serde_json::from_reader(File::open(&inventory_path)?)?;
    let input = inventory["artifacts"].as_array().filter(|input| !input.is_empty())
        .ok_or("Inventory contains no selected runtime artifacts.")?;
    let root = repo_root();
    let legal_name = Regex::new("(?i)license|licence|notice|copying|copyright")?;
    let mut source = TextPaths::new();
    source_texts(&root, &root.join("android/app/src/main/assets/legal"), &mut source)?;
    let mut packaged = TextPaths::new();
    let mut apk_record = Value::Null;
    if let Some(path) = &apk_path {
        let hash = file_sha(File::open(path)?)?;
        legal_entries(File::open(path)?, &legal_name, "", &mut |name, data| {
            packaged.entry(sha(&data)).or_default().push(name);
        })?;
        apk_record = json!({"path": path.canonicalize()?, "sha256": hash});
    }
    let apk = apk_path.as_ref().map(|_| &packaged);
    let mut selected = BTreeSet::new();
    let mut artifacts = Vec::new();
    let mut embedded = Vec::new();
    let mut failures = Vec::new();
    for artifact in input {
        if artifact.get("external").is_some_and(|value| !python_truth(value)) {
            continue;
        }
        let component = required_string(artifact, "component")?;
        selected.insert(component);
        let path = Path::new(required_string(artifact, "path")?);
        let mut item = json!({"component": component, "path": path, "legal_texts": 0});
        let start = embedded.len();
        let result = (|| -> std::result::Result<(), ZipError> {
            item["sha256"] = json!(file_sha(File::open(path)?)?);
            legal_entries(File::open(path)?, &legal_name, "", &mut |name, data| {
                let digest = sha(&data);
                let mut record = json!({"component": component, "entry": name, "sha256": digest, "bytes": data.len()});
                field_paths(&mut record, &digest, &source, apk);
                embedded.push(record);
            })
        })();
        if let Err(error) = result {
            match error {
                ZipError::Io(_) | ZipError::InvalidArchive(_) => {
                    failures.push(json!({"component": component, "path": path, "error": error.to_string()}));
                }
                error => return Err(error.into()),
            }
        }
        item["legal_texts"] = json!(embedded.len() - start);
        artifacts.push(item);
    }
    let manual_path = root.join("docs/verification/current-dependency-notices.json");
    let (mut manual, mut inactive) = (Vec::new(), Vec::new());
    if manual_path.exists() {
        let file: Value = serde_json::from_reader(File::open(manual_path)?)?;
        if let Some(records) = file.get("records") {
            for record in records.as_array().ok_or("Invalid manual notice records")? {
                if selected.contains(required_string(record, "component")?) {
                    let mut item = record.clone();
                    field_paths(&mut item, required_string(record, "text_sha256")?, &source, apk);
                    manual.push(item);
                } else {
                    inactive.push(record.clone());
                }
            }
        }
    }
    let unmatched: Vec<_> = if apk.is_some() {
        embedded.iter().chain(&manual)
            .filter(|record| record["apk_entries"].as_array().is_none_or(Vec::is_empty)).collect()
    } else {
        Vec::new()
    };
    let compose = Regex::new(r"(?:^androidx\.compose|^org\.jetbrains\.compose|:koin-compose)")?;
    let telemetry = Regex::new("(?i)glean|telemetry|analytics|measurement|crashlytics|sentry|posthog|amplitude")?;
    let runtime = json!({
        "compose": selected.iter().filter(|component| compose.is_match(component)).collect::<Vec<_>>(),
        "glance": selected.iter().filter(|component| component.starts_with("androidx.glance:")).collect::<Vec<_>>(),
        "telemetry_or_analytics_review": selected.iter().filter(|component| telemetry.is_match(component)).collect::<Vec<_>>(),
    });
    let report = json!({
        "scope": "Exact-text comparison for the selected dependency graph. No embedded legal file does not mean no legal obligation; POM/source review remains necessary.",
        "variant": inventory["variant"],
        "inventory": inventory_path.canonicalize()?,
        "runtime_stack_candidates": runtime,
        "apk": apk_record,
        "artifacts": artifacts,
        "embedded_legal_texts": embedded,
        "manual_source_notices": manual,
        "manual_notices_not_in_selected_graph": inactive,
        "unreadable_artifacts": failures,
        "unmatched_apk_legal_texts": unmatched,
        "artifacts_without_embedded_legal_texts": artifacts.iter().filter(|item| item["legal_texts"].as_u64() == Some(0))
            .map(|item| &item["component"]).collect::<Vec<_>>(),
    });
    if let Some(parent) = report_path.parent().filter(|path| !path.as_os_str().is_empty()) {
        fs::create_dir_all(parent)?;
    }
    let mut text = serde_json::to_string_pretty(&report)?;
    text.push('\n');
    fs::write(&report_path, text)?;
    println!("{}", json!({
        "report": report_path,
        "variant": report["variant"],
        "artifacts": artifacts.len(),
        "embedded_legal_texts": embedded.len(),
        "manual_notices": manual.len(),
        "unreadable_artifacts": failures.len(),
        "unmatched_apk_texts": apk.map(|_| unmatched.len()),
        "inactive_manual_records": inactive.len(),
        "apk_verified": apk.is_some(),
    }));
    if failures.is_empty() {
        Ok(())
    } else {
        Err(Exit { code: 2, message: String::new() }.into())
    }
}
