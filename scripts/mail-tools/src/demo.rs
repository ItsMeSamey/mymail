//! Regenerate the index of the checked-in synthetic demo mailbox.

use crate::Result;
use serde_json::{Map, Value};
use std::{fmt::Write, fs, path::Path};

const SPECIAL: [&str; 6] = ["inbox", "drafts", "sent", "spam", "trash", "archive"];

fn name(path: &Path) -> Result<&str> {
    path.file_name().and_then(|name| name.to_str())
        .ok_or_else(|| format!("Invalid demo mailbox filename: {}", path.display()).into())
}

fn children(path: &Path) -> Result<Vec<std::path::PathBuf>> {
    let mut entries = fs::read_dir(path)?
        .map(|entry| entry.map(|value| value.path()))
        .collect::<std::io::Result<Vec<_>>>()?;
    entries.sort_unstable();
    Ok(entries)
}

fn folder_node(folder: &Path) -> Result<Option<Value>> {
    let folder_name = name(folder)?;
    let special = SPECIAL.contains(&folder_name.to_lowercase().as_str());
    let mut messages = Vec::new();
    let mut folders = Map::new();
    for path in if folder.is_dir() { children(folder)? } else { Vec::new() } {
        if path.is_dir() {
            if let Some(node) = folder_node(&path)? {
                folders.insert(name(&path)?.into(), node);
            }
        } else if path.is_file() {
            let file = name(&path)?;
            if let Some(stem) = file.strip_suffix(".eml") {
                messages.push(if stem.is_empty() { file } else { stem }.to_owned());
            }
        }
    }
    messages.sort_unstable();
    if !special && messages.is_empty() && folders.is_empty() {
        return Ok(None);
    }
    let title = folder_name.replace(['-', '_'], " ").split_whitespace()
        .map(|word| {
            let mut chars = word.chars();
            let first = chars.next().expect("split_whitespace returned a nonempty word");
            first.to_uppercase().chain(chars.as_str().to_lowercase().chars()).collect::<String>()
        }).collect::<Vec<_>>().join(" ");
    let mut node = Map::new();
    node.insert("name".into(), title.into());
    node.insert("type".into(), if special { folder_name.to_uppercase() } else { "REGULAR".into() }.into());
    node.insert("messageServerIds".into(), serde_json::to_value(messages)?);
    if !folders.is_empty() {
        node.insert("subFolders".into(), Value::Object(folders));
    }
    Ok(Some(Value::Object(node)))
}

pub fn run(args: &[String]) -> Result<()> {
    if !args.is_empty() {
        return Err("Usage: mail-tools demo-mailbox".into());
    }
    let mailbox = crate::repo_root()
        .join("android/app/src/demoMail/resources/mailbox");
    let mut index = Map::new();
    for special in SPECIAL {
        if let Some(node) = folder_node(&mailbox.join(special))? {
            index.insert(special.into(), node);
        }
    }
    for folder in children(&mailbox)? {
        if folder.is_dir() && !SPECIAL.contains(&name(&folder)?) {
            if let Some(node) = folder_node(&folder)? {
                index.insert(name(&folder)?.into(), node);
            }
        }
    }
    let json = serde_json::to_string_pretty(&Value::Object(index))?;
    let mut escaped = String::new();
    for line in json.lines() {
        // serde_json uses two spaces; the existing fixture generator uses four.
        escaped.extend(line.chars().take_while(|ch| *ch == ' '));
        for ch in line.chars() {
            if ch >= '\u{7f}' {
                for unit in ch.encode_utf16(&mut [0; 2]) {
                    write!(escaped, "\\u{unit:04x}")?;
                }
            } else {
                escaped.push(ch);
            }
        }
        escaped.push('\n');
    }
    fs::write(mailbox.join("contents.json"), escaped)?;
    Ok(())
}
