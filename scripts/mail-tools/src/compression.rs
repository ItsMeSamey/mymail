//! Verify an unsigned delivery APK against its packaged input.

use crate::{apk_size::sha256, private_text, Result};
use serde_json::json;
use std::{collections::{BTreeMap, BTreeSet}, fs::File, io::{self, Read, Seek, SeekFrom}, path::Path};
use zip::ZipArchive;

const STORED: u16 = 0;
const DEFLATED: u16 = 8;

fn le16(bytes: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes(bytes[offset..offset + 2].try_into().unwrap())
}

fn le32(bytes: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes(bytes[offset..offset + 4].try_into().unwrap())
}

struct Entry {
    name: String,
    manifest: bool,
    offset: u64,
    flags: u16,
    method: u16,
    date_time: u32,
    crc: u32,
    size: u64,
    created: u16,
    extract_version: u8,
    internal_attr: u16,
    external_attr: u32,
    extra: Vec<u8>,
    comment: Vec<u8>,
}

impl Entry {
    fn same_metadata(&self, other: &Self, resource_changed: bool) -> bool {
        self.method == other.method && self.date_time == other.date_time
            && (resource_changed || (self.crc == other.crc && self.size == other.size))
            && self.created == other.created && self.extract_version == other.extract_version
            && self.internal_attr == other.internal_attr && self.external_attr == other.external_attr
            && self.extra == other.extra && self.comment == other.comment
    }
}

fn ordered_entries(archive: &mut ZipArchive<File>, file: &mut File) -> Result<Vec<Entry>> {
    if archive.has_duplicate_names() { return Err("Duplicate APK entry".into()); }
    archive.validate_header_consistency()?;
    let mut names = BTreeSet::new();
    let mut entries = Vec::<Entry>::with_capacity(archive.len());
    for index in 0..archive.len() {
        let record = archive.by_index_raw(index)?;
        let mut name = crate::archive::central_name(file, record.central_header_start())?;
        let manifest = name == "AndroidManifest.xml";
        if let Some(end) = name.find('\0') { name.truncate(end); }
        if !names.insert(name.clone()) { return Err("Duplicate APK entry".into()); }
        if entries.last().is_some_and(|previous| previous.offset > record.header_start()) {
            return Err("APK central directory differs from physical order".into());
        }
        let mut header = [0; 46];
        file.seek(SeekFrom::Start(record.central_header_start()))?;
        file.read_exact(&mut header)?;
        if !header.starts_with(b"PK\x01\x02") { return Err("Invalid APK central header".into()); }
        file.seek(SeekFrom::Current(i64::from(le16(&header, 28))))?;
        let mut extra = vec![0; usize::from(le16(&header, 30))];
        let mut comment = vec![0; usize::from(le16(&header, 32))];
        file.read_exact(&mut extra)?;
        file.read_exact(&mut comment)?;
        entries.push(Entry {
            manifest,
            name, offset: record.header_start(), flags: le16(&header, 8), method: le16(&header, 10),
            date_time: le32(&header, 12), crc: le32(&header, 16), size: record.size(),
            created: le16(&header, 4), extract_version: header[6], internal_attr: le16(&header, 36),
            external_attr: le32(&header, 38), extra, comment,
        });
    }
    Ok(entries)
}

fn verify_order<'a>(original: &'a [Entry], packed: &'a [Entry]) -> Result<BTreeMap<&'a str, usize>> {
    let mut outputs = BTreeMap::new();
    for (index, entry) in packed.iter().enumerate() { outputs.insert(entry.name.as_str(), index); }
    let inputs = original.iter().map(|entry| (entry.name.as_str(), entry)).collect::<BTreeMap<_, _>>();
    if !inputs.keys().eq(outputs.keys()) {
        return Err("APK contains duplicate, missing or additional entries".into());
    }
    let mut moved = BTreeSet::new();
    let mut source = original.iter();
    let mut expected = source.next();
    for entry in packed {
        let name = entry.name.as_str();
        if expected.is_some_and(|entry| entry.name == name) {
            expected = source.next();
            while expected.is_some_and(|entry| moved.remove(entry.name.as_str())) { expected = source.next(); }
        } else if expected.is_some_and(|entry| entry.name.ends_with(".so") && entry.method == STORED) {
            if !(name.starts_with("res/") && inputs[name].method == DEFLATED) {
                return Err(format!("Unexpected APK entry before native library: {name}").into());
            }
            moved.insert(name);
        } else {
            return Err(format!("Unexpected APK entry order at {name}").into());
        }
    }
    if expected.is_some() || !moved.is_empty() { return Err("Incomplete APK entry order".into()); }
    Ok(outputs)
}

fn verify_storage_alignment(file: &mut File, entries: &[Entry]) -> Result<()> {
    for entry in entries {
        let mut header = [0; 30];
        file.seek(SeekFrom::Start(entry.offset))?;
        if file.read_exact(&mut header).is_err() || !header.starts_with(b"PK\x03\x04") {
            return Err(format!("Invalid APK local header: {}", entry.name).into());
        }
        if (le16(&header, 6), le16(&header, 8)) != (entry.flags, entry.method) {
            return Err(format!("APK local flags or method differ: {}", entry.name).into());
        }
        if entry.method == STORED {
            let payload = entry.offset + 30 + u64::from(le16(&header, 26)) + u64::from(le16(&header, 28));
            let alignment = if entry.name.ends_with(".so") { 16384 } else { 4 };
            if payload % alignment != 0 {
                return Err(format!("Unaligned stored APK entry: {}", entry.name).into());
            }
        }
    }
    Ok(())
}

fn same_payload(mut before: impl Read, mut after: impl Read) -> Result<bool> {
    let (mut left, mut right) = ([0; 32768], [0; 32768]);
    loop {
        let count = before.read(&mut left)?;
        if count == 0 { return Ok(after.read(&mut right[..1])? == 0); }
        match after.read_exact(&mut right[..count]) {
            Ok(()) if left[..count] == right[..count] => {}
            Ok(()) => return Ok(false),
            Err(error) if error.kind() == io::ErrorKind::UnexpectedEof => return Ok(false),
            Err(error) => return Err(error.into()),
        }
    }
}

pub fn run(args: &[String]) -> Result<()> {
    let mut positional = false;
    let mut paths = Vec::new();
    for arg in args {
        if !positional && arg == "--" { positional = true; continue; }
        if !positional && matches!(arg.as_str(), "-h" | "--help") {
            println!("Verify an unsigned delivery APK against its packaged input.\nUsage: mail-tools verify-compression INPUT OUTPUT");
            return Ok(());
        }
        if !positional && arg.starts_with('-') { return Err(format!("Unknown option: {arg}").into()); }
        paths.push(Path::new(arg));
    }
    let [source, result] = paths.as_slice() else { return Err("Expected input and output APK paths".into()); };
    let mut before = ZipArchive::new(File::open(source)?)?;
    let mut after = ZipArchive::new(File::open(result)?)?;
    let originals = ordered_entries(&mut before, &mut File::open(source)?)?;
    let mut result_file = File::open(result)?;
    let outputs = ordered_entries(&mut after, &mut result_file)?;
    let index = verify_order(&originals, &outputs)?;
    verify_storage_alignment(&mut result_file, &outputs)?;
    if before.comment() != after.comment() { return Err("APK comment changed".into()); }
    let mut resource_table = serde_json::Value::Null;
    for (original_index, original) in originals.iter().enumerate() {
        let name = original.name.as_str();
        let output_index = index[name];
        let packed = &outputs[output_index];
        let mut changed = false;
        if name == "resources.arsc" {
            let (mut original_table, mut packed_table) = (Vec::new(), Vec::new());
            before.by_index(original_index)?.read_to_end(&mut original_table)?;
            after.by_index(output_index)?.read_to_end(&mut packed_table)?;
            changed = original_table != packed_table;
            if changed {
                let mut manifest = Vec::new();
                let manifest_index = originals.iter().position(|e| e.manifest)
                    .ok_or(zip::result::ZipError::FileNotFound)?;
                before.by_index(manifest_index)?.read_to_end(&mut manifest)?;
                resource_table = private_text::verify(&original_table, &packed_table, &manifest, None)?;
                if packed.size > original.size || packed.method != STORED {
                    return Err("Resource table must shrink and remain directly mappable".into());
                }
            }
        }
        if !original.same_metadata(packed, changed) {
            return Err(format!("APK entry metadata changed: {name}").into());
        }
        // SDK Zopfli marks deflated streams as maximum compression.
        let flags_ok = packed.flags == original.flags
            || original.method == DEFLATED && packed.flags == ((original.flags & !6) | 2);
        if !flags_ok || (name != "resources.arsc" && !same_payload(before.by_index(original_index)?, after.by_index(output_index)?)?) {
            return Err(format!("APK entry flags or payload changed: {name}").into());
        }
    }
    let input_bytes = std::fs::metadata(source)?.len();
    let output_bytes = result_file.metadata()?.len();
    println!("{}", serde_json::to_string_pretty(&json!({
        "entries": originals.len(),
        "resourceTable": resource_table,
        "inputBytes": input_bytes,
        "outputBytes": output_bytes,
        "bytesSaved": i64::try_from(i128::from(input_bytes) - i128::from(output_bytes))?,
        "inputSha256": sha256(source)?,
        "outputSha256": sha256(result)?,
    }))?);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(name: &str, method: u16) -> Entry {
        Entry {
            manifest: name == "AndroidManifest.xml",
            name: name.into(), method, offset: 0, flags: 0, date_time: 0,
            crc: 0, size: 0, created: 0, extract_version: 0, internal_attr: 0,
            external_attr: 0, extra: Vec::new(), comment: Vec::new(),
        }
    }

    #[test]
    fn only_deflated_resources_may_move_before_stored_native_library() -> Result<()> {
        let inputs = [entry("lib/x/a.so", STORED), entry("res/a", DEFLATED), entry("assets/a", DEFLATED)];
        let allowed = [entry("res/a", DEFLATED), entry("lib/x/a.so", STORED), entry("assets/a", DEFLATED)];
        assert_eq!(verify_order(&inputs, &allowed)?["lib/x/a.so"], 1);
        let rejected = [entry("assets/a", DEFLATED), entry("lib/x/a.so", STORED), entry("res/a", DEFLATED)];
        assert!(verify_order(&inputs, &rejected).is_err());
        Ok(())
    }

    #[test]
    fn payload_comparison_checks_tail_and_chunk_boundaries() -> Result<()> {
        let bytes = vec![17; 65537];
        assert!(same_payload(bytes.as_slice(), bytes.as_slice())?);
        assert!(!same_payload(bytes.as_slice(), &bytes[..65536])?);
        let mut different = bytes.clone();
        different[32768] = 18;
        assert!(!same_payload(bytes.as_slice(), different.as_slice())?);
        Ok(())
    }
}
