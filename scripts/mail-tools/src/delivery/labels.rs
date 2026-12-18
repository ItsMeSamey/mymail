//! Keep the resource-name ABI while collapsing eligible translated label names.
use crate::Result;
use regex::Regex;
use roxmltree::{Document, ParsingOptions};
use std::collections::BTreeSet;
use std::ffi::{OsStr, OsString};
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

const ANDROID_TOOLS: &str = "http://schemas.android.com/tools";

fn xml_text(path: &Path) -> Result<String> {
    let bytes = fs::read(path)?;
    if let Some(bytes) = bytes.strip_prefix(b"\xff\xfe") {
        utf16(bytes, u16::from_le_bytes)
    } else if let Some(bytes) = bytes.strip_prefix(b"\xfe\xff") {
        utf16(bytes, u16::from_be_bytes)
    } else if let Some(bytes) = bytes.strip_prefix(b"\xef\xbb\xbf") {
        Ok(String::from_utf8(bytes.to_vec())?)
    } else {
        Ok(String::from_utf8(bytes)?)
    }
}

fn utf16(bytes: &[u8], word: fn([u8; 2]) -> u16) -> Result<String> {
    let chunks = bytes.chunks_exact(2);
    if !chunks.remainder().is_empty() {
        return Err("Incomplete UTF-16 XML code unit".into());
    }
    Ok(String::from_utf16(&chunks.map(|chunk| word([chunk[0], chunk[1]])).collect::<Vec<_>>())?)
}

fn parse_xml(xml: &str) -> Result<Document<'_>> {
    Ok(Document::parse_with_options(
        xml,
        ParsingOptions { allow_dtd: false, ..ParsingOptions::default() },
    )?)
}

pub fn translated_labels(paths: &[PathBuf]) -> Result<BTreeSet<String>> {
    let mut labels = BTreeSet::new();
    for path in paths {
        let xml = xml_text(path)?;
        let document = parse_xml(&xml)?;
        for label in document.root_element().children().filter(|node| node.is_element()) {
            let tag = label.tag_name().name();
            if !matches!(tag, "string" | "plurals") || label.attribute("translatable") == Some("false") {
                continue;
            }
            // DOM's original (non-namespace-aware) tagName requires an
            // unprefixed name, while allowing inherited/default namespaces.
            let start = label.range().start;
            let unprefixed = xml[start..]
                .strip_prefix('<')
                .and_then(|source| source.strip_prefix(tag))
                .and_then(|rest| rest.as_bytes().first())
                .is_some_and(|&byte| matches!(byte, b' ' | b'\t' | b'\r' | b'\n' | b'/' | b'>'));
            if unprefixed {
                labels.insert(format!("{tag}/{}", label.attribute("name").unwrap_or_default()));
            }
        }
    }
    Ok(labels)
}

pub fn native_lookup_names(path: &Path) -> Result<BTreeSet<String>> {
    let xml = xml_text(path)?;
    let document = parse_xml(&xml)?;
    let keep = document.root_element().attribute((ANDROID_TOOLS, "keep")).unwrap_or_default();
    let exact = Regex::new(r"\A@[a-z]+/[A-Za-z0-9_.]+\z")?;
    let mut names = BTreeSet::new();
    for reference in keep.split(',').map(str::trim).filter(|name| !name.is_empty()) {
        // Do not silently accept a package prefix or wildcard. AAPT2 and
        // the resource shrinker must share these exact symbol references.
        if !exact.is_match(reference) {
            return Err(format!("Invalid native resource keep entry: {reference}").into());
        }
        names.insert(reference[1..].to_owned());
    }
    if names.is_empty() {
        return Err("Missing native resource-name ABI".into());
    }
    Ok(names)
}

fn dump(aapt2: &Path, args: &[&OsStr]) -> Result<String> {
    let output = Command::new(aapt2)
        .arg("dump")
        .args(args)
        .stderr(Stdio::inherit())
        .output()?;
    if !output.status.success() {
        return Err(format!("AAPT2 dump {args:?} failed ({})", output.status).into());
    }
    Ok(String::from_utf8_lossy(&output.stdout).into_owned())
}

/// Write the original table symbols and return either the input or a compact
/// AAPT2 result. The caller owns the APK's private scratch directory.
pub fn optimize(
    input: &Path,
    scratch: &Path,
    labels: &BTreeSet<String>,
    keep: &Path,
    symbols: &Path,
    aapt2: &Path,
) -> Result<PathBuf> {
    let apk = input.as_os_str();
    let table = dump(aapt2, &["resources".as_ref(), "--no-values".as_ref(), apk])?;
    let mut name = OsString::from(input.file_name().ok_or("Missing input APK filename")?);
    name.push(".txt");
    fs::create_dir_all(symbols)?;
    fs::write(symbols.join(name), &table)?;

    if !dump(aapt2, &["overlayable".as_ref(), apk])?.trim().is_empty() {
        return Ok(input.to_owned());
    }
    let manifest = dump(aapt2, &["xmltree".as_ref(), apk, "--file".as_ref(), "AndroidManifest.xml".as_ref()])?;
    let reference = Regex::new(r"@(0x[0-9a-fA-F]+)")?;
    let exposed: BTreeSet<_> =
        reference.captures_iter(&manifest).map(|capture| capture.get(1).unwrap().as_str()).collect();
    let native = native_lookup_names(keep)?;
    let whitespace = Regex::new(r"[ \t\n\x0b\x0c\r]+")?;
    let mut keep_config = String::new();
    let mut selected = false;
    for line in table.split(['\r', '\n']).filter(|line| line.starts_with("    resource ")) {
        let mut fields = whitespace.splitn(line.trim(), 4);
        let (_, Some(id), Some(name)) = (fields.next(), fields.next(), fields.next()) else {
            return Err(format!("Unexpected AAPT2 resource: {line}").into());
        };
        if fields.next().is_none()
            && labels.contains(name)
            && !native.contains(name)
            && !exposed.contains(id)
        {
            selected = true;
        } else {
            if !keep_config.is_empty() {
                keep_config.push('\n');
            }
            keep_config.push_str(name);
            keep_config.push_str("#no_collapse");
        }
    }
    if !selected {
        return Ok(input.to_owned());
    }

    keep_config.push('\n');
    let config = scratch.join("text.cfg");
    fs::write(&config, keep_config)?;
    let optimized = scratch.join("text.apk");
    let status = Command::new(aapt2)
        .args(["optimize", "--collapse-resource-names", "--deduplicate-entry-values", "--resources-config-path"])
        .arg(config)
        .arg("-o")
        .arg(&optimized)
        .arg(input)
        .status()?;
    if !status.success() {
        return Err(format!("AAPT2 optimize {} failed ({status})", input.display()).into());
    }
    Ok(optimized)
}
