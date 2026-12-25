use crate::{
    add_group,
    cache::{Inputs, write_atomic},
    registry::{Package, registry_notice},
    runtime::runtime_notices,
};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    env,
    error::Error,
    fs,
    path::{Path, PathBuf},
};
use toml::Value;
use walkdir::WalkDir;

const REGISTRY_SOURCE: &str = "registry+https://github.com/rust-lang/crates.io-index";
const RENDERER_LICENSES: [&str; 3] = ["LICENSE-APACHE", "LICENSE-MIT", "vendor/LICENSE-MPL-2.0"];
const JNI_LICENSES: [&str; 2] = ["LICENSE-MIT", "LICENSE-APACHE"];

fn string_field<'a>(table: &'a Value, key: &str) -> Result<&'a str, Box<dyn Error>> {
    table
        .get(key)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("Missing or invalid {key}").into())
}

pub fn notices(root: &Path, inputs: &Inputs, out: &Path) -> Result<(), Box<dyn Error>> {
    let renderer = root.join("crates/mail-renderer");
    let toolchain = fs::read_to_string(renderer.join("toolchain.txt"))?;
    let mut lock: toml::Table = toml::from_str(&fs::read_to_string(root.join("crates/android-runtime/Cargo.lock"))?)?;
    let Some(Value::Array(mut rows)) = lock.remove("package") else {
        return Err("Android runtime lockfile has no package array".into());
    };
    let cargo_home = env::var_os("CARGO_HOME")
        .map(PathBuf::from)
        .or_else(|| env::home_dir().map(|home| home.join(".cargo")))
        .ok_or("Cannot find Cargo home; set CARGO_HOME")?;
    let mut groups = Vec::new();
    let mut index = vec![
        "MyMail Android runtime and its locked dependencies".into(),
        "Sources: crates/android-runtime/Cargo.lock and crates/mailcraft".into(),
        String::new(),
    ];
    for filename in ["LICENSE-APACHE", "LICENSE-MIT", "NOTICE"] {
        add_group(&mut groups, fs::read(root.join("crates/mailcraft").join(filename))?,
                  format!("MailCraft / {filename}"));
    }
    let mpl = fs::read(renderer.join("vendor/LICENSE-MPL-2.0"))?;
    for filename in RENDERER_LICENSES {
        add_group(
            &mut groups,
            fs::read(renderer.join(filename))?,
            format!("Mail renderer / {filename}"),
        );
    }
    rows.extend(runtime_notices(
        &renderer,
        inputs,
        &mut index,
        &mut groups,
        toolchain.trim(),
    )?);
    let mut packages: Vec<((String, String), Package)> = Vec::new();
    for row in rows {
        let name = string_field(&row, "name")?;
        let key = (name.to_owned(), string_field(&row, "version")?.to_owned());
        let source = row.get("source");
        if source.is_none() && (name.starts_with("mailcraft-") ||
            matches!(name, "mail-android-runtime" | "mail-jni" | "mail-backend" | "mail-pii" | "mail-pii-derive")) {
            index.push(format!("{name} {} | local source", key.1));
            continue;
        }
        if source.and_then(Value::as_str) != Some(REGISTRY_SOURCE) {
            return Err(format!("Unrecognized Android dependency source for {name}").into());
        }
        let package = registry_notice(&row, inputs, &cargo_home)?;
        if let Some((_, existing)) = packages.iter_mut().find(|(id, _)| *id == key) {
            *existing = package;
        } else {
            packages.push((key, package));
        }
    }

    // Preserve the locked order and use the final registry record for the JNI project notice.
    let mut jni_licenses = packages
        .iter()
        .find(|((name, version), _)| name == "jni-sys" && version == "0.4.1")
        .map(|(_, p)| JNI_LICENSES.map(|filename| p.files.get(filename).cloned()));
    for ((name, version), Package { manifest, url, mut files }) in packages {
        let label = format!("{name} {version}");
        let declared_file = manifest
            .get("license-file")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty());
        let license_id = manifest
            .get("license")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
            .or(declared_file)
            .ok_or_else(|| format!("Missing license declaration for {label}"))?;
        let authors = manifest
            .get("authors")
            .map(|authors| -> Result<Vec<&str>, Box<dyn Error>> {
                authors
                    .as_array()
                    .ok_or("Invalid authors array")?
                    .iter()
                    .map(|author| author.as_str().ok_or_else(|| "Invalid author".into()))
                    .collect()
            })
            .transpose()?
            .unwrap_or_default();
        index.push(format!("{label} | {license_id} | {url} | {}", authors.join(", ")));
        let has_grant = files.keys().any(|file| {
            !file.contains('/') && {
                let lower = file.to_ascii_lowercase();
                ["licen", "copying", "copyright", "unlicense"]
                    .into_iter()
                    .any(|prefix| lower.starts_with(prefix))
            }
        });
        if !has_grant && declared_file.is_none() {
            match (license_id, name.as_str(), version.as_str()) {
                ("MIT OR Apache-2.0", "imap-codec" | "imap-types", _) |
                ("MIT OR Apache-2.0 OR LGPL-2.1-or-later", "r-efi", _) => {
                    files.insert("declared Apache-2.0".into(), fs::read(renderer.join("LICENSE-APACHE"))?);
                }
                ("MPL-2.0", _, _) => {
                    files.insert("declared MPL-2.0".into(), mpl.clone());
                }
                (_, "jni-sys-macros", "0.4.1") => {
                    let texts = jni_licenses.take().ok_or("Missing jni-sys 0.4.1 license source")?;
                    for (filename, data) in JNI_LICENSES.into_iter().zip(texts) {
                        files.insert(
                            format!("jni-sys project / {filename}"),
                            data.ok_or_else(|| format!("jni-sys 0.4.1 lacks {filename}"))?,
                        );
                    }
                }
                (_, "void", "1.0.2") => {
                    // The 1.0.2 crate declares MIT and the project later supplied the full text.
                    let source = "https://raw.githubusercontent.com/reem/rust-void/ea5a2526d7a81ff45960525b62a3dbfd34c1703c/LICENSE-MIT";
                    files.insert(
                        "rust-void project / LICENSE-MIT".into(),
                        inputs.read(
                            source,
                            "cdc52ff9219a75ecc314567c862e31a369afe276ee75884f4211cf8cbacd2667",
                            &[],
                        )?,
                    );
                }
                _ => return Err(format!("No license text for {label} ({license_id})").into()),
            }
        }
        for (filename, data) in files {
            add_group(&mut groups, data, format!("{label} / {filename}"));
        }
    }

    let assets = root.join("android/app/src/main/assets");
    let legal_assets = assets.join("legal");
    let mut existing = HashMap::new();
    if legal_assets.is_dir() {
        // Sort component-wise, matching pathlib order; do not descend into symlinked children.
        for entry in WalkDir::new(legal_assets).min_depth(1).sort_by_file_name() {
            let entry = entry?;
            if entry.path().is_file() {
                existing
                    .entry(Sha256::digest(fs::read(entry.path())?))
                    .or_insert(entry.path().strip_prefix(&assets)?.to_path_buf());
            }
        }
    }
    let mut notice = index.join("\n").into_bytes();
    for (data, labels) in groups {
        notice.extend_from_slice(b"\n\n");
        notice.extend_from_slice(labels.join("\n").as_bytes());
        notice.extend_from_slice(b"\n\n");
        if let Some(path) = existing.get(&Sha256::digest(&data)) {
            notice.extend_from_slice(format!("See assets/{}", path.display()).as_bytes());
        } else {
            notice.extend(data);
        }
    }
    notice.push(b'\n');
    write_atomic(&out.join("legal/mail-renderer-NOTICES.txt"), &notice)
}
