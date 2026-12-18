//! Verify and atomically stage a registered native artifact.

use std::fs::{self, File};
use std::io::{self, Read};
use std::path::Path;

use sha2::{Digest, Sha256};

use crate::Result;

pub const LIBRARY: &str = "libsmallthingz_ui_jni.so";

pub fn digest(path: &Path) -> Result<String> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    loop {
        let count = match file.read(&mut buffer) {
            Ok(count) => count,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error.into()),
        };
        if count == 0 {
            break;
        }
        hasher.update(&buffer[..count]);
    }
    Ok(format!("{:x}", hasher.finalize()))
}

pub fn verified(path: &Path, expected: &str) -> Result<()> {
    if !path.is_file() || digest(path)? != expected {
        return Err(format!("Missing or changed registered native input: {}", path.display()).into());
    }
    Ok(())
}

pub fn copy_verified(source: &Path, destination: &Path, expected: &str) -> Result<()> {
    verified(source, expected)?;
    let name = destination
        .file_name()
        .ok_or_else(|| format!("Invalid native staging destination: {}", destination.display()))?;
    let parent = destination
        .parent()
        .filter(|path| !path.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent)?;
    let temporary = tempfile::Builder::new()
        .prefix(".native-stage-")
        .tempdir_in(parent)?;
    let copy = temporary.path().join(name);
    io::copy(&mut File::open(source)?, &mut File::create(&copy)?)?;
    verified(&copy, expected)?;
    fs::rename(&copy, destination)?;
    temporary.close()?;
    Ok(())
}

pub const READER_PAINT: [&str; 2] = ["android_reader_contrast.rs", "android_canvas.rs"];

/// Qualification binds the complete replacement producer, not just legacy files.
pub fn require_producer_inputs<'a>(inputs: impl IntoIterator<Item = (&'a str, &'a str)>) -> Result<()> {
    let inputs: std::collections::BTreeMap<_, _> = inputs.into_iter().collect();
    for file in READER_PAINT {
        let name = format!("native/mail-renderer/src/{file}");
        let hash = inputs.get(name.as_str()).ok_or_else(|| format!("Native release does not register producer input {name}"))?;
        verified(&crate::runtime_dir().join("../mail-renderer/src").join(file), hash)?;
    }
    let producer = crate::runtime_dir().join("producer");
    let mut required = vec![producer.join("Cargo.toml"), producer.join("Cargo.lock")];
    let mut directories = vec![producer.join("src")];
    while let Some(directory) = directories.pop() {
        for entry in fs::read_dir(directory)? {
            let entry = entry?;
            let path = entry.path();
            let kind = entry.file_type()?;
            if kind.is_dir() { directories.push(path); }
            else if kind.is_file() { required.push(path); }
            else { return Err(format!("Unsupported producer source entry: {}", path.display()).into()); }
        }
    }
    for path in required {
        let relative = path.strip_prefix(&producer)?;
        let name = format!("native/android-runtime/producer/{}", relative.to_str().ok_or("Non-UTF-8 producer input")?);
        if !inputs.contains_key(name.as_str()) {
            return Err(format!("Native release does not register producer input {name}; qualify the complete Rust producer and matching libraries before staging").into());
        }
        verified(&path, inputs[name.as_str()])?;
    }
    Ok(())
}
