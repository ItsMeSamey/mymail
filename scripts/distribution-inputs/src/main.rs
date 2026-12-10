//! Prepare pinned Mail widget artwork and native distribution notices.
mod cache;
mod notices;
mod registry;
mod runtime;

use cache::{write_atomic, Inputs};
use std::{env, error::Error, path::PathBuf};

fn add_group(groups: &mut Vec<(Vec<u8>, Vec<String>)>, data: Vec<u8>, label: String) {
    if let Some((_, labels)) = groups.iter_mut().find(|(bytes, _)| *bytes == data) {
        labels.push(label);
    } else {
        groups.push((data, vec![label]));
    }
}

fn run() -> Result<(), Box<dyn Error>> {
    let mut args = env::args_os().skip(1);
    let kind = args.next().ok_or("Expected widget or notices")?;
    let mut out = None;
    let mut cache = None;
    let mut offline = false;
    while let Some(arg) = args.next() {
        match arg.to_str() {
            Some("--out") => out = Some(PathBuf::from(args.next().ok_or("Missing --out value")?)),
            Some("--cache") => cache = Some(PathBuf::from(args.next().ok_or("Missing --cache value")?)),
            Some("--offline") => offline = true,
            _ => return Err(format!("Unknown argument: {}", arg.to_string_lossy()).into()),
        }
    }
    let out = out.ok_or("Missing --out")?;
    let inputs = Inputs { cache: cache.ok_or("Missing --cache")?, offline };
    let root = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../..");
    match kind.to_str() {
        Some("widget") => {
            let png = inputs.read(
                "https://raw.githubusercontent.com/thunderbird/thunderbird-android/2d881297d9005af4d8035d382f078d07aaa0e079/feature/widget/message-list/src/main/res/drawable-xxhdpi/message_list_widget_preview.png",
                "c0b7bec3adcddd5ad917d1c42453d15c79a204f95733c1f54bcdd07616e4d363",
                &[],
            )?;
            write_atomic(&out.join("drawable-xxhdpi/message_list_widget_preview.png"), &png)
        }
        Some("notices") => notices::notices(&root, &inputs, &out),
        _ => Err("Expected widget or notices".into()),
    }
}

fn main() {
    if let Err(error) = run() {
        eprintln!("{error}");
        std::process::exit(1);
    }
}
