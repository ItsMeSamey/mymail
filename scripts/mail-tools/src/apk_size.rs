use crate::Result;
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};
use std::{collections::BTreeSet, fs::{self, File}, io::{self, Read}, path::{Path, PathBuf}};
use zip::ZipArchive;

pub(crate) fn sha256(path: &Path) -> Result<String> {
    let mut source = File::open(path)?;
    let mut digest = Sha256::new();
    let mut buffer = [0; 64 * 1024];
    loop {
        let count = source.read(&mut buffer)?;
        if count == 0 { break; }
        digest.update(&buffer[..count]);
    }
    Ok(format!("{:x}", digest.finalize()))
}

#[derive(Default)]
struct Bucket {
    stored_bytes: u64,
    expanded_bytes: u64,
    entries: u64,
    apk_percent: Option<f64>,
}

impl Bucket {
    fn add(&mut self, stored: u64, expanded: u64) {
        self.stored_bytes += stored;
        self.expanded_bytes += expanded;
        self.entries += 1;
    }
}

fn two_places(value: f64) -> f64 {
    // Formatting rounds the original binary float, including half-even ties.
    format!("{value:.2}").parse().unwrap()
}

fn category(name: &str) -> &'static str {
    if name.strip_prefix("classes").and_then(|name| name.strip_suffix(".dex"))
        .is_some_and(|suffix| suffix.bytes().all(|byte| byte.is_ascii_digit())) {
        "dex"
    } else if name == "resources.arsc" || name.starts_with("res/") {
        "resources"
    } else if name.starts_with("lib/") {
        "native_libraries"
    } else if name.starts_with("assets/") {
        "assets"
    } else {
        "other_entries"
    }
}

fn bucket<'a>(groups: &'a mut Vec<(String, Bucket)>, name: &str) -> &'a mut Bucket {
    let index = groups.iter().position(|(key, _)| key == name).unwrap_or_else(|| {
        groups.push((name.to_owned(), Bucket::default()));
        groups.len() - 1
    });
    &mut groups[index].1
}

fn object(groups: Vec<(String, Bucket)>) -> Map<String, Value> {
    groups.into_iter().map(|(name, sizes)| {
        let mut value = json!({
            "stored_bytes": sizes.stored_bytes,
            "expanded_bytes": sizes.expanded_bytes,
            "entries": sizes.entries,
        });
        if let Some(percent) = sizes.apk_percent {
            value["apk_percent"] = json!(percent);
        }
        (name, value)
    }).collect()
}

fn analyze(path: &Path) -> Result<Value> {
    let file = File::open(path)?;
    let size = file.metadata()?.len();
    let mut archive = ZipArchive::new(file)?;
    let (mut groups, mut abis, mut entries) = (Vec::new(), Vec::new(), Vec::new());
    let mut stored_total = 0_i128;
    // Preserve every central-directory occurrence (including repeated names).
    // zip 0.6.6 keeps a Vec plus a separate last-name lookup map. In contrast,
    // zip 9.9.0 read/zip_archive.rs inserts entries into a name-keyed IndexMap
    // before by_index; that version cannot replace this enumeration unchanged.
    // Recheck the actual reader source when upgrading, not only the API name:
    // https://docs.rs/zip/0.6.6/src/zip/read.rs.html
    // https://docs.rs/zip/9.9.0/src/zip/read/zip_archive.rs.html
    for index in 0..archive.len() {
        let entry = archive.by_index_raw(index)?;
        let name = entry.name();
        if name.ends_with('/') { continue; }
        let stored = entry.compressed_size();
        let expanded = entry.size();
        stored_total += i128::from(stored);
        bucket(&mut groups, category(name)).add(stored, expanded);
        if let Some((abi, _)) = name.strip_prefix("lib/").and_then(|name| name.split_once('/')) {
            bucket(&mut abis, abi).add(stored, expanded);
        }
        entries.push((stored, name.to_owned(), expanded));
    }
    for (_, group) in &mut groups {
        group.apk_percent = Some(two_places(100.0 * group.stored_bytes as f64 / size as f64));
    }
    entries.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
    let largest = entries.into_iter().take(15).map(|(stored, name, expanded)| json!({
        "path": name, "stored_bytes": stored, "expanded_bytes": expanded
    })).collect::<Vec<_>>();
    Ok(json!({
        "artifact": fs::canonicalize(path)?,
        "apk_bytes": size,
        "sha256": sha256(path)?,
        "groups": object(groups),
        "abis": object(abis),
        "zip_signing_alignment_overhead_bytes": i64::try_from(i128::from(size) - stored_total)?,
        "largest_entries": largest,
    }))
}

pub fn run(args: &[String]) -> Result<()> {
    let (mut apk, mut output, mut label, mut source_commit, mut compare) = (None, None, None, None, None);
    let mut args = args.iter().map(String::as_str);
    let mut positional = false;
    while let Some(arg) = args.next() {
        if arg == "--" && !positional { positional = true; continue; }
        if !positional && arg.starts_with('-') {
            let (name, inline) = arg.split_once('=').map_or((arg, None), |(k, v)| (k, Some(v)));
            let destination = match name {
                "-h" | "--help" if inline.is_none() => {
                    println!("Measure actual ZIP payload sizes.\nUsage: mail-tools apk-size APK [--output PATH] [--label LABEL] [--source-commit SHA] [--compare REPORT]");
                    return Ok(());
                }
                "--output" => &mut output,
                "--label" => &mut label,
                "--source-commit" => &mut source_commit,
                "--compare" => &mut compare,
                _ => return Err(format!("Unknown option: {arg}").into()),
            };
            *destination = Some(inline.or_else(|| args.next().filter(|v| !v.starts_with('-')))
                .ok_or_else(|| format!("{name} requires a value"))?);
        } else if apk.replace(PathBuf::from(arg)).is_some() {
            return Err("Expected one APK".into());
        }
    }
    let mut report = analyze(&apk.ok_or("APK path is required")?)?;
    if let Some(label) = label.filter(|s| !s.is_empty()) { report["label"] = json!(label); }
    if let Some(commit) = source_commit.filter(|s| !s.is_empty()) { report["source_commit"] = json!(commit); }
    if let Some(reference) = compare {
        let baseline: Value = serde_json::from_slice(&fs::read(reference)?)?;
        let baseline_size = baseline["apk_bytes"].as_i64().filter(|&size| size != 0).ok_or("Invalid baseline size")?;
        let delta = report["apk_bytes"].as_i64().ok_or("Invalid APK size")?
            .checked_sub(baseline_size).ok_or("APK size delta is out of range")?;
        let before = baseline["groups"].as_object().ok_or("Invalid baseline groups")?;
        let after = report["groups"].as_object().ok_or("Invalid APK groups")?;
        let names = before.keys().chain(after.keys()).collect::<BTreeSet<_>>();
        let stored = |group: Option<&Value>| -> Result<i64> {
            group.map_or(Ok(0), |g| g["stored_bytes"].as_i64().ok_or_else(|| "Invalid stored size".into()))
        };
        let mut deltas = Map::new();
        for name in names {
            deltas.insert(name.clone(), json!(stored(after.get(name))? - stored(before.get(name))?));
        }
        report["comparison"] = json!({
            "reference_report": reference,
            "reference_sha256": baseline.get("sha256").ok_or("Missing baseline SHA-256")?,
            "apk_bytes_delta": delta,
            "apk_percent_delta": two_places(100.0 * delta as f64 / baseline_size as f64),
            "stored_bytes_delta": deltas,
            "limitation": "Compare build type, signing, ABIs, locales and source revisions before attributing changes.",
        });
    }
    let text = serde_json::to_string_pretty(&report)? + "\n";
    if let Some(output) = output { fs::write(output, text)?; }
    else { io::Write::write_all(&mut io::stdout().lock(), text.as_bytes())?; }
    Ok(())
}
