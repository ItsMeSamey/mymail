//! Source delivery APK projection, alignment, and companion staging.
//! AGP owns APK artifact admission, metadata, and subsequent signing tasks.

mod labels;
mod order;
mod raw_read;
mod raw_write;
#[cfg(test)]
mod tests;

use crate::Result;
use raw_read::RawArchive;
use serde_json::Value;
use std::{
    collections::BTreeSet,
    ffi::OsStr,
    fs::{self, File, Metadata},
    io::{self, BufReader, Read},
    path::{Component, Path, PathBuf},
    process::{Command, ExitStatus},
};

const METADATA: &str = "output-metadata.json";
const USAGE: &str = "Usage: mail-tools compress-delivery-apks --request PATH";

struct Request {
    input_root: PathBuf,
    output_root: PathBuf,
    temp_root: PathBuf,
    text_symbols: PathBuf,
    text_resources: Vec<PathBuf>,
    keep: PathBuf,
    aapt2: PathBuf,
    zipalign: PathBuf,
    artifacts: Vec<PathBuf>,
}

impl Request {
    fn read(path: &Path) -> Result<Self> {
        let value: Value = serde_json::from_reader(BufReader::new(File::open(path)?))?;
        let field = |name: &str| -> Result<&Value> {
            value.get(name).ok_or_else(|| format!("Missing delivery request field: {name}").into())
        };
        fn parse_path(value: &Value, name: &str) -> Result<PathBuf> {
            value.as_str().filter(|path| !path.is_empty()).map(PathBuf::from)
                .ok_or_else(|| format!("Expected a path in delivery request field: {name}").into())
        }
        let one = |name: &str| -> Result<PathBuf> { parse_path(field(name)?, name) };
        let many = |name: &str| -> Result<Vec<PathBuf>> {
            field(name)?.as_array().ok_or_else(|| format!("Expected an array in delivery request field: {name}"))?
                .iter().map(|value| parse_path(value, name)).collect()
        };
        Ok(Self {
            input_root: one("input_root")?,
            output_root: one("output_root")?,
            temp_root: one("temp_root")?,
            text_symbols: one("text_symbols")?,
            text_resources: many("text_resources")?,
            keep: one("keep")?,
            aapt2: one("aapt2")?,
            zipalign: one("zipalign")?,
            artifacts: many("artifacts")?,
        })
    }

    fn run(&self) -> Result<()> {
        let input = fs::canonicalize(&self.input_root)?;
        if !input.is_dir() {
            return Err("Delivery APK input root is not a directory".into());
        }
        let artifacts = self.relative_artifacts(&input)?;

        let output = create_root(&self.output_root)?;
        let temp = create_root(&self.temp_root)?;
        let symbols = create_root(&self.text_symbols)?;
        let roots = [input.as_path(), &output, &temp, &symbols];
        for (index, root) in roots.iter().enumerate() {
            if roots[index + 1..].iter().any(|other| root.starts_with(other) || other.starts_with(root)) {
                return Err("Delivery input, output, temporary and text-symbol roots must be separate".into());
            }
        }

        sync_companions(&input, &output, true)?;
        let labels = labels::translated_labels(&self.text_resources)?;
        let mut previous: Option<(PathBuf, PathBuf)> = None;
        for path in artifacts {
            let raw = input.join(&path);
            let output = output.join(&path);
            let parent = output.parent().ok_or("Invalid delivery APK output path")?;
            fs::create_dir_all(parent)?;
            let scratch = tempfile::Builder::new().prefix("delivery-").tempdir_in(&temp)?;
            let compact = labels::optimize(&raw, scratch.path(), &labels, &self.keep, &symbols, &self.aapt2)?;
            let reused = if let Some((previous_input, previous_output)) = &previous {
                self.reuse(&raw, previous_input, previous_output, &compact, &output, scratch.path())?
            } else {
                false
            };
            if !reused {
                remove_file_if_exists(&output)?;
                let ordered = scratch.path().join("ordered.apk");
                stage_ordered_apk(&raw, &ordered, &compact, &raw)?;
                self.checked_align(|command| command.args(["-z", "-P", "16", "4"]).arg(&ordered).arg(&output))?;
                self.checked_align(|command| command.args(["-c", "-P", "16", "4"]).arg(&output))?;
                previous = Some((raw, output));
            }
        }
        Ok(())
    }

    fn relative_artifacts(&self, input: &Path) -> Result<Vec<PathBuf>> {
        let mut seen = BTreeSet::new();
        self.artifacts.iter().map(|artifact| {
            let relative = if let Ok(relative) = artifact.strip_prefix(&self.input_root) {
                relative
            } else if let Ok(relative) = artifact.strip_prefix(input) {
                relative
            } else if artifact.is_relative() {
                artifact
            } else {
                return Err(format!("APK outside delivery input root: {}", artifact.display()).into());
            };
            if relative.extension() != Some(OsStr::new("apk"))
                || relative.components().any(|part| !matches!(part, Component::Normal(_))) {
                return Err(format!("Invalid delivery APK path: {}", artifact.display()).into());
            }
            let raw = input.join(relative);
            if fs::canonicalize(&raw)? != raw || !raw.is_file() {
                return Err(format!("Delivery APK must be a regular file under its input root: {}", raw.display()).into());
            }
            if !seen.insert(relative.to_path_buf()) {
                return Err(format!("Repeated delivery APK: {}", relative.display()).into());
            }
            Ok(relative.to_path_buf())
        }).collect()
    }

    fn reuse(&self, raw: &Path, previous_input: &Path, previous_output: &Path, compact: &Path,
        output: &Path, scratch: &Path) -> Result<bool> {
        let outcome = (|| -> Result<bool> {
            let attempt = scratch.join("reuse");
            fs::create_dir(&attempt)?;
            if !matches_previous_input(raw, previous_input, &attempt)? {
                return Ok(false);
            }
            let staged = attempt.join("ordered.apk");
            stage_ordered_apk(raw, &staged, compact, previous_output)?;
            if !self.align(|command| command.args(["-P", "16", "4"]).arg(&staged).arg(output))?.success() {
                return Ok(false);
            }
            Ok(self.align(|command| command.args(["-c", "-P", "16", "4"]).arg(output))?.success())
        })();
        // Only files owned by this attempt live here. The outer tempdir retries
        // cleanup on drop if the OS rejects this immediate retirement.
        let _ = fs::remove_dir_all(scratch.join("reuse"));
        match outcome {
            Err(error) if error.is::<io::Error>()
                || matches!(error.downcast_ref(), Some(zip::result::ZipError::Io(_))) =>
            {
                eprintln!("Falling back to full APK compression: {error}");
                Ok(false)
            }
            other => other,
        }
    }

    fn align(&self, args: impl FnOnce(&mut Command) -> &mut Command) -> Result<ExitStatus> {
        let mut command = Command::new(&self.zipalign);
        args(&mut command);
        // Failed execution is a tool failure, not an IOException from the
        // optional ZIP projection. Do not run a second align after spawn failure.
        command.status().map_err(|error| format!("{command:?}: {error}").into())
    }

    fn checked_align(&self, args: impl FnOnce(&mut Command) -> &mut Command) -> Result<()> {
        let status = self.align(args)?;
        if !status.success() {
            return Err(format!("zipalign failed ({status})").into());
        }
        Ok(())
    }
}

fn create_root(path: &Path) -> Result<PathBuf> {
    fs::create_dir_all(path)?;
    Ok(fs::canonicalize(path)?)
}

fn metadata_if_exists(path: &Path) -> io::Result<Option<Metadata>> {
    match path.symlink_metadata() {
        Ok(metadata) => Ok(Some(metadata)),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error),
    }
}

fn remove_file_if_exists(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        other => other,
    }
}

fn remove_entry(path: &Path, metadata: &Metadata) -> io::Result<()> {
    if metadata.is_dir() { fs::remove_dir_all(path) } else { fs::remove_file(path) }
}

/// Synchronize generated companion files (e.g. ART profile sidecars), excluding
/// APKs and the root metadata file as the original Gradle Sync task did.
fn sync_companions(input: &Path, output: &Path, root: bool) -> Result<()> {
    let mut kept = BTreeSet::new();
    for source in fs::read_dir(input)? {
        let source = source?;
        let name = source.file_name();
        if name.as_encoded_bytes().ends_with(b".apk") || (root && name == METADATA) {
            continue;
        }
        let kind = source.file_type()?;
        if !kind.is_dir() && !kind.is_file() {
            return Err(format!("Expected a regular delivery companion: {}", source.path().display()).into());
        }
        let target = output.join(&name);
        if let Some(metadata) = metadata_if_exists(&target)? {
            if (kind.is_dir() && !metadata.is_dir()) || (kind.is_file() && !metadata.is_file()) {
                remove_entry(&target, &metadata)?;
            }
        }
        if kind.is_dir() {
            fs::create_dir_all(&target)?;
            sync_companions(&source.path(), &target, false)?;
        } else {
            // Replace rather than truncate an existing destination inode.
            let staged = tempfile::Builder::new().prefix(".companion-").tempfile_in(output)?;
            fs::copy(source.path(), staged.path())?;
            staged.persist(&target).map_err(|error| error.error)?;
        }
        kept.insert(name);
    }
    for target in fs::read_dir(output)? {
        let target = target?;
        if !kept.contains(&target.file_name()) {
            let path = target.path();
            if let Some(metadata) = metadata_if_exists(&path)? {
                remove_entry(&path, &metadata)?;
            }
        }
    }
    Ok(())
}

pub(crate) fn matches_previous_input(input: &Path, previous: &Path, scratch: &Path) -> Result<bool> {
    let current = RawArchive::open(input)?;
    let donor = RawArchive::open(previous)?;
    if current.entries.iter().any(|entry| !matches!(entry.method, 0 | 8)) {
        return Ok(false);
    }
    let names = current.entries.iter().map(|entry| entry.name.as_str()).collect::<BTreeSet<_>>();
    let valid_native = regex::Regex::new(r"\Alib/[^/]+/[^/]+\.so\z")?;
    if names.iter().any(|name| donor.entry(name).is_none())
        || donor.entries.iter().any(|entry| !names.contains(entry.name.as_str()) && !valid_native.is_match(&entry.name)) {
        return Ok(false);
    }

    let mut order = current.entries.iter().collect::<Vec<_>>();
    // Kotlin's sorted() uses UTF-16 string ordering, not UTF-8 byte ordering.
    order.sort_by(|left, right| left.name.encode_utf16().cmp(right.name.encode_utf16()));
    let donor_order = order.iter().map(|entry| {
        donor.entry(&entry.name).map(|entry| (&donor, entry))
            .ok_or_else(|| format!("Missing donor APK entry: {}", entry.name))
    }).collect::<std::result::Result<Vec<_>, _>>()?;
    let here = scratch.join("current-entries.zip");
    let there = scratch.join("previous-entries.zip");
    let result = (|| -> Result<bool> {
        raw_write::write_projection(&here, &current.comment, order.into_iter().map(|entry| (&current, entry)))?;
        raw_write::write_projection(&there, &donor.comment, donor_order)?;
        same_bytes(&here, &there)
    })();
    let _ = fs::remove_file(here);
    let _ = fs::remove_file(there);
    result
}

/// Direct write of the same raw projection for the failure-cleanup check.
pub(crate) fn project_complete_archive(input: &Path, output: &Path) -> Result<()> {
    let archive = RawArchive::open(input)?;
    raw_write::write_projection(output, &archive.comment, archive.entries.iter().map(|entry| (&archive, entry)))
}

fn same_bytes(left: &Path, right: &Path) -> Result<bool> {
    let mut left = File::open(left)?;
    let mut right = File::open(right)?;
    let mut remaining = left.metadata()?.len();
    if remaining != right.metadata()?.len() {
        return Ok(false);
    }
    let (mut first, mut second) = ([0_u8; 64 * 1024], [0_u8; 64 * 1024]);
    while remaining != 0 {
        let count = remaining.min(first.len() as u64) as usize;
        left.read_exact(&mut first[..count])?;
        right.read_exact(&mut second[..count])?;
        if first[..count] != second[..count] {
            return Ok(false);
        }
        remaining -= count as u64;
    }
    Ok(true)
}

fn stage_ordered_apk(input: &Path, output: &Path, resource_apk: &Path, payload: &Path) -> Result<()> {
    let original = RawArchive::open(input)?;
    let resources = RawArchive::open(resource_apk)?;
    let donor = (payload != input).then(|| RawArchive::open(payload)).transpose()?;
    let payload = donor.as_ref().unwrap_or(&original);
    let table = resources.entry(order::TABLE_NAME).ok_or("Missing APK resource table")?;
    let entries = original.entries.iter().map(|entry| order::Entry {
        name: entry.name.clone(), compressed_size: entry.compressed_size,
        compression_method: entry.method, payload_offset: entry.payload_offset,
    }).collect::<Vec<_>>();
    let planned = order::plan(&entries, table.compressed_size)?;
    let ordered = planned.iter().map(|name| {
        if name == order::TABLE_NAME {
            Ok((&resources, table))
        } else {
            payload.entry(name).map(|entry| (payload, entry))
                .ok_or_else(|| format!("Missing selected APK payload entry: {name}"))
        }
    }).collect::<std::result::Result<Vec<_>, _>>()?;
    raw_write::write_projection(output, &payload.comment, ordered)
}

pub fn run(args: &[String]) -> Result<()> {
    match args {
        [help] if matches!(help.as_str(), "-h" | "--help") => {
            println!("{USAGE}");
            Ok(())
        }
        [flag, path] if flag == "--request" && !path.is_empty() => Request::read(Path::new(path))?.run(),
        _ => Err(crate::Exit { code: 2, message: USAGE.into() }.into()),
    }
}
