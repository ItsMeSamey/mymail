use crate::cache::Inputs;
use flate2::read::GzDecoder;
use std::{
    collections::BTreeMap,
    error::Error,
    fs,
    io::{self, Read},
    path::{Path, PathBuf},
};
use tar::Archive;

pub struct Package {
    pub manifest: toml::Value,
    pub url: String,
    pub files: BTreeMap<String, Vec<u8>>,
}

fn required_string<'a>(value: &'a toml::Value, key: &str) -> Result<&'a str, Box<dyn Error>> {
    value
        .get(key)
        .and_then(toml::Value::as_str)
        .ok_or_else(|| format!("Missing or invalid {key} in Cargo metadata").into())
}

fn legal_name(name: &str) -> bool {
    let stem = name
        .split(['-', '_', '.', ' '])
        .next()
        .unwrap_or_default();
    !name.contains('\n')
        && matches!(
            stem.to_ascii_lowercase().as_str(),
            "license"
                | "licenses"
                | "licence"
                | "licences"
                | "copying"
                | "notice"
                | "notices"
                | "copyright"
                | "unlicense"
                | "patents"
                | "authors"
        )
}

fn local_archives(cargo_home: &Path, archive: &str) -> io::Result<Vec<PathBuf>> {
    let directory = cargo_home.join("registry/cache");
    let entries = match fs::read_dir(directory) {
        Ok(entries) => entries,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(Vec::new()),
        Err(error) => return Err(error),
    };
    let mut paths = Vec::new();
    for entry in entries {
        let path = entry?.path().join(archive);
        if path.is_file() {
            paths.push(path);
        }
    }
    paths.sort();
    Ok(paths)
}

pub fn registry_notice(
    row: &toml::Value,
    inputs: &Inputs,
    cargo_home: &Path,
) -> Result<Package, Box<dyn Error>> {
    let name = required_string(row, "name")?;
    let version = required_string(row, "version")?;
    // These are Cargo registry identifiers, not arbitrary path or URL components.
    if name.is_empty()
        || !name
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"-_".contains(&c))
        || version.is_empty()
        || !version
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b".-+".contains(&c))
    {
        return Err(format!("Invalid Cargo registry identifier: {name} {version}").into());
    }
    let archive = format!("{name}-{version}.crate");
    let url = format!("https://static.crates.io/crates/{name}/{archive}");
    let content = inputs.read(
        &url,
        required_string(row, "checksum")?,
        &local_archives(cargo_home, &archive)?,
    )?;
    let prefix = format!("{name}-{version}/");
    let manifest_path = format!("{prefix}Cargo.toml");

    // First resolve the normalized package manifest so arbitrary declared license
    // files can be selected even if they precede Cargo.toml in the archive.
    let mut manifest_text = None;
    for entry in Archive::new(GzDecoder::new(&content[..])).entries()? {
        let mut entry = entry?;
        if entry.path_bytes().as_ref() == manifest_path.as_bytes() {
            if !entry.header().entry_type().is_file() {
                return Err(format!("{archive} contains a non-regular Cargo.toml").into());
            }
            let mut value = String::new();
            entry.read_to_string(&mut value)?;
            manifest_text = Some(value);
        }
    }
    let manifest_text = manifest_text.ok_or_else(|| format!("{archive} lacks Cargo.toml"))?;
    let manifest: toml::Value = toml::from_str(&manifest_text)?;
    let manifest = manifest
        .get("package")
        .filter(|package| package.is_table())
        .ok_or_else(|| format!("{archive} lacks a package table"))?
        .clone();
    let declared = manifest
        .get("license-file")
        .map(|value| {
            value
                .as_str()
                .ok_or_else(|| format!("{archive} has an invalid license-file"))
        })
        .transpose()?;

    let mut files = BTreeMap::new();
    for entry in Archive::new(GzDecoder::new(&content[..])).entries()? {
        let mut entry = entry?;
        let kind = entry.header().entry_type();
        if !(kind.is_file() || kind.is_contiguous() || kind.is_gnu_sparse()) {
            continue;
        }
        let path_bytes = entry.path_bytes();
        let Some(relative) = path_bytes.strip_prefix(prefix.as_bytes()) else {
            continue;
        };
        let relative = std::str::from_utf8(relative)?;
        if relative.starts_with('/') || relative.split('/').any(|part| part == "..") {
            return Err(format!("{archive} contains an unsafe archive path: {relative}").into());
        }
        let components: Vec<_> = relative
            .split('/')
            .filter(|part| !part.is_empty() && *part != ".")
            .collect();
        let Some((basename, parents)) = components.split_last() else {
            continue;
        };
        let path = components.join("/");
        if declared == Some(path.as_str())
            || legal_name(basename)
            || parents.iter().any(|part| {
                part.eq_ignore_ascii_case("licenses") || part.eq_ignore_ascii_case("licences")
            })
        {
            let mut bytes = Vec::new();
            entry.read_to_end(&mut bytes)?;
            files.insert(path, bytes);
        }
    }
    if let Some(declared) = declared.filter(|declared| !declared.is_empty()) {
        if !files.contains_key(declared) {
            return Err(format!("{archive} lacks its declared {declared}").into());
        }
    }

    Ok(Package {
        manifest,
        url,
        files,
    })
}
