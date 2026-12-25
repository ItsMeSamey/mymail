use crate::{add_group, cache::Inputs};
use regex::bytes::Regex;
use serde_json::{Map, Value};
use std::{collections::HashSet, error::Error, fs, path::Path, str};

fn object<'a>(
    value: &'a Value,
    field: &str,
) -> Result<&'a Map<String, Value>, Box<dyn Error>> {
    value
        .as_object()
        .ok_or_else(|| format!("Expected an object for {field} in runtime-notices.json").into())
}

fn string<'a>(value: &'a Value, field: &str) -> Result<&'a str, Box<dyn Error>> {
    value
        .as_str()
        .ok_or_else(|| format!("Expected a string for {field} in runtime-notices.json").into())
}

pub fn runtime_notices(
    renderer: &Path,
    inputs: &Inputs,
    index: &mut Vec<String>,
    groups: &mut Vec<(Vec<u8>, Vec<String>)>,
    toolchain: &str,
) -> Result<Vec<toml::Value>, Box<dyn Error>> {
    // The four qualified Android link jobs use build-std plus r27d CRT, builtins and unwind.
    let sources: Value = serde_json::from_slice(&fs::read(renderer.join("runtime-notices.json"))?)?;
    if string(&sources["rustToolchain"], "rustToolchain")? != toolchain {
        return Err(format!("Refresh the renderer runtime notices for {toolchain}").into());
    }
    let selected = object(
        &sources["standardLibraryRegistryPackages"],
        "standardLibraryRegistryPackages",
    )?;
    for (name, version) in selected {
        string(version, name)?;
    }

    let c_copyright = Regex::new(r"(?s-u)\A(?:\s*/\*.*?\*/)+")?;
    let rust_copyright = Regex::new(r"(?m-u)^// Copyright[^\n]*(?:\n//[^\n]*)*")?;
    let mut registry = Vec::new();
    let mut found = HashSet::new();
    for (name, project) in object(&sources["projects"], "projects")? {
        let source = string(&project["source"], "source")?;
        index.push(format!("{name} | {source}"));
        for (path, entry) in object(&project["files"], "files")? {
            let checksum = string(&entry["sha256"], "sha256")?;
            let mut data = inputs.read(&format!("{source}{path}"), checksum, &[])?;
            let extract = match entry.get("extract") {
                Some(value) => string(value, "extract")?,
                None => "text",
            };
            let pattern = match extract {
                "stdLock" => {
                    let lock: toml::Value = toml::from_str(str::from_utf8(&data)?)?;
                    let packages = lock
                        .get("package")
                        .and_then(toml::Value::as_array)
                        .ok_or("Pinned Rust source lock has no package list")?;
                    for package in packages {
                        let name = package
                            .get("name")
                            .and_then(toml::Value::as_str)
                            .ok_or("Pinned Rust source lock has a package without a name")?;
                        let version = package
                            .get("version")
                            .and_then(toml::Value::as_str)
                            .ok_or("Pinned Rust source lock has a package without a version")?;
                        if selected.get(name).and_then(Value::as_str) == Some(version) {
                            if !found.insert(name.to_owned()) {
                                return Err(format!(
                                    "Pinned Rust source lock repeats renderer runtime crate {name} {version}"
                                )
                                .into());
                            }
                            registry.push(package.clone());
                        }
                    }
                    continue;
                }
                "cCopyright" => Some(&c_copyright),
                "rustCopyright" => Some(&rust_copyright),
                "text" => None,
                _ => return Err(format!("Unknown license extraction {extract}").into()),
            };
            if let Some(pattern) = pattern {
                let block = pattern
                    .find(&data)
                    .map(|matched| matched.as_bytes())
                    .filter(|block| {
                        block
                            .windows(b"copyright".len())
                            .any(|window| window.eq_ignore_ascii_case(b"copyright"))
                    })
                    .ok_or_else(|| format!("Missing upstream copyright block: {path}"))?;
                data = block.to_vec();
            }
            add_group(groups, data, format!("{name} / {path}"));
        }
    }
    if let Some(missing) = selected.keys().find(|name| !found.contains(*name)) {
        return Err(format!("Pinned Rust source lock lacks renderer runtime crate {missing}").into());
    }
    Ok(registry)
}
