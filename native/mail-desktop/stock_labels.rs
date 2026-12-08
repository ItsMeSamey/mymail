//! Project stock Mail captions from the same Mail component checkout Cargo selected for the UI.
use serde_json::Value;
use std::{collections::BTreeMap, env, fmt::Write, fs, path::{Path, PathBuf}, process::Command};

// Order is shared with catalog::StockLabel.
const KEYS: [&str; 8] = [
    "action_copy_email_address", "action_copy_name_and_email_address",
    "message_to_label", "unknown_recipient",
    "special_mailbox_name_inbox", "special_mailbox_name_outbox",
    "folder_list_empty", "message_list_empty",
];

fn catalog_directory() -> PathBuf {
    // Workspace selection and source replacement belong to Cargo (including cargo vendor).
    // Do not guess the registry/cache location, fetch another checkout, or run another build.
    let manifest = PathBuf::from(env::var_os("CARGO_MANIFEST_DIR").unwrap()).join("Cargo.toml");
    let result = Command::new(env::var_os("CARGO").expect("Cargo executable"))
        .args(["metadata", "--format-version=1", "--offline", "--locked", "--filter-platform"])
        .arg(env::var_os("TARGET").expect("Cargo build target"))
        .arg("--manifest-path").arg(&manifest).output().expect("Read Cargo metadata");
    assert!(result.status.success(), "Cannot locate the selected Mail component catalogs: {}",
        String::from_utf8_lossy(&result.stderr));
    let graph: Value = serde_json::from_slice(&result.stdout).expect("Cargo metadata JSON");
    let root = graph["resolve"]["root"].as_str().expect("Mail package ID");
    let node = graph["resolve"]["nodes"].as_array().unwrap().iter()
        .find(|node| node["id"] == root).expect("Mail package dependencies");
    let dep = node["deps"].as_array().unwrap().iter().find(|dep| dep["name"] == "smallthingz_native_ui")
        .expect("Mail's direct native-ui-components dependency");
    let sdk = graph["packages"].as_array().unwrap().iter().find(|pkg| pkg["id"] == dep["pkg"])
        .expect("Resolved native-ui-components manifest");
    let workspace = Path::new(graph["workspace_root"].as_str().unwrap());
    println!("cargo:rerun-if-changed={}", workspace.join("Cargo.lock").display());
    Path::new(sdk["manifest_path"].as_str().unwrap()).parent().unwrap().join("app/mail/translations")
}

// Plain Android labels: the shared generator's escaped apostrophes and the Hebrew
// captions' escaped double quotes. Reject markup, format strings and unfamiliar escapes.
fn label(node: roxmltree::Node<'_, '_>) -> String {
    let raw = node.text().unwrap_or_default();
    let raw = raw.strip_prefix('"').and_then(|s| s.strip_suffix('"')).unwrap_or(raw);
    let mut text = String::with_capacity(raw.len());
    let mut chars = raw.chars();
    while let Some(c) = chars.next() {
        match c {
            '\\' => match chars.next() {
                Some(quote @ ('\'' | '"')) => text.push(quote),
                _ => panic!("Unsupported Android escape in {:?}", node.attribute("name")),
            },
            '%' | '"' | '\0'..='\x1f' => panic!("Unsupported Android caption {:?}", node.attribute("name")),
            _ => text.push(c),
        }
    }
    assert!(!node.children().any(|n| n.is_element()) && !text.is_empty() &&
        !text.starts_with(['@', '?']) && text.split_whitespace().collect::<Vec<_>>().join(" ") == text,
        "Unsupported Android caption for {:?}", node.attribute("name"));
    text
}

pub fn generate(out: &Path) {
    println!("cargo:rerun-if-changed=Cargo.toml");
    println!("cargo:rerun-if-changed=stock_labels.rs");
    let dir = catalog_directory();
    println!("cargo:rerun-if-changed={}", dir.display());
    let mut rows = BTreeMap::new();
    for entry in fs::read_dir(&dir).expect("Read selected Mail translation catalogs") {
        let entry = entry.unwrap();
        if !fs::metadata(entry.path()).unwrap().is_dir() { continue; }
        let file = entry.path().join("strings.xml");
        let xml = fs::read_to_string(&file).unwrap_or_else(|e| panic!("{}: {e}", file.display()));
        let doc = roxmltree::Document::parse(&xml).unwrap_or_else(|e| panic!("{}: {e}", file.display()));
        assert!(doc.root_element().has_tag_name("resources"), "Invalid catalog: {}", file.display());
        let mut row: [Option<String>; KEYS.len()] = std::array::from_fn(|_| None);
        for node in doc.root_element().children().filter(|n| n.has_tag_name("string")) {
            if let Some(i) = KEYS.iter().position(|&key| node.attribute("name") == Some(key)) {
                assert!(row[i].replace(label(node)).is_none(), "Duplicate caption in {}", file.display());
            }
        }
        if row.iter().any(Option::is_some) {
            rows.insert(entry.file_name().into_string().expect("Catalog language ID"), row);
        }
    }
    let english = rows.get("en").expect("English Mail catalog").each_ref()
        .map(|label| label.as_deref().expect("English Mail caption"));
    let mut rust = format!("pub(super) const DEFAULT: [&str; {}] = {english:?};\n", KEYS.len());
    rust.push_str("pub(super) fn lookup(id: &str, slot: usize) -> Option<&'static str> { match id {\n");
    for (id, row) in rows {
        write!(rust, "{id:?}").unwrap();
        match id.as_str() {
            "iw" => rust.push_str(" | \"he\""),
            "in" => rust.push_str(" | \"id\""),
            _ if id.contains('-') => write!(rust, " | {:?}", id.replace('-', "_")).unwrap(),
            _ => {}
        }
        writeln!(rust, " => {row:?}[slot],").unwrap();
    }
    rust.push_str("_ => None,\n} }\n");
    fs::write(out.join("stock_labels.rs"), rust).unwrap();
}
