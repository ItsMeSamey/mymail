//! Project the selected Mail SDK and residual app resources into one stock caption table.
use serde_json::Value;
use std::{collections::BTreeMap, env, fmt::Write, fs, path::{Path, PathBuf}, process::Command};

// Order is shared with catalog::StockLabel.
const KEYS: [&str; 75] = [
    "action_copy_email_address", "action_copy_name_and_email_address",
    "message_to_label", "unknown_recipient",
    "special_mailbox_name_inbox", "special_mailbox_name_outbox",
    "folder_list_empty", "message_list_empty",
    "message_compose_reply_header_fmt", "message_compose_reply_header_fmt_with_date",
    "compose_title_compose", "compose_title_reply", "action_compose_message_to",
    "message_list_not_synced", "global_settings_sender_above_subject_label", "unknown_sender",
    "global_settings_preview_lines_label",
    "general_settings_message_list_date_time_format_title", "general_settings_message_list_date_time_format_contextual",
    "general_settings_message_list_date_time_format_full", "general_settings_message_list_date_time_format_iso",
    "preview_encrypted", "global_settings_show_correspondent_names_label",
    "reply_to_label", "expand_content_description",
    "sort_by_date", "sort_earliest_first", "sort_latest_first",
    "account_setup_auto_select_folder", "account_settings_no_folder_selected", "message_list_error_folder_not_found",
    "sort_by", "sort_by_arrival",
    "sort_by_unread", "sort_by_flag", "sort_unread_first", "sort_unread_last", "sort_flagged_first", "sort_flagged_last",
    "unread_widget_choose_account_title",
    "sort_by_subject", "sort_subject_alpha", "sort_subject_re_alpha",
    "mcp_previous", "mcp_next",
    "sort_by_attach", "sort_attach_first", "sort_unattached_first",
    "sort_by_sender", "sort_sender_alpha", "sort_sender_re_alpha",
    "account_settings_quote_style_label", "account_settings_quote_style_prefix", "account_settings_quote_style_header",
    "message_compose_quote_header_separator", "message_compose_quote_header_from", "message_compose_quote_header_send_date",
    "message_compose_quote_header_to", "message_compose_quote_header_cc", "message_compose_quote_header_subject",
    "message_view_recipients_format", "message_view_additional_recipient_prefix", "message_view_to_me_text",
    "forward_action", "compose_title_forward", "compose_source_unavailable", "read_receipt",
    "home_folder_unread_count", "home_folder_starred_count", "copy_action", "webview_contextmenu_link_copy_action",
    "show_headers_action", "generic_loading_error", "webview_contextmenu_email_copy_action", "webview_contextmenu_link_text_copy_action",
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
    let nodes = graph["resolve"]["nodes"].as_array().unwrap();
    let dependency = |id: &str, name: &str| {
        let node = nodes.iter().find(|node| node["id"] == id).expect("Resolved Mail crate");
        node["deps"].as_array().unwrap().iter().find(|dep| dep["name"] == name)
            .and_then(|dep| dep["pkg"].as_str()).expect("Mail catalog dependency")
    };
    // The passive reader's text package is part of the same pinned source tree.
    // Qt does not select the legacy widget crate, even for catalog discovery.
    let reader = dependency(root, "mail_reader_document");
    let text = dependency(reader, "smallthingz_mail_text");
    let sdk = graph["packages"].as_array().unwrap().iter().find(|pkg| pkg["id"] == text)
        .expect("Resolved reader text manifest");
    let workspace = Path::new(graph["workspace_root"].as_str().unwrap());
    println!("cargo:rerun-if-changed={}", workspace.join("Cargo.lock").display());
    let package = Path::new(sdk["manifest_path"].as_str().unwrap()).parent().unwrap();
    let catalogs = package.join("../../translations");
    if catalogs.is_dir() { return catalogs; }
    // A vendored text crate may omit its siblings. Cargo vendor retains the
    // full component package beside it for builds with the legacy feature.
    let vendor = package.parent().expect("Vendored package root");
    vendor.join("smallthingz-native-ui/app/mail/translations")
}

// Plain Android labels: the shared generator's escaped apostrophes and the Hebrew
// captions' escaped double quotes. Reject markup, format strings and unfamiliar escapes.
fn label(node: roxmltree::Node<'_, '_>) -> String {
    let raw = node.text().unwrap_or_default();
    let raw = raw.strip_prefix('"').and_then(|s| s.strip_suffix('"')).unwrap_or(raw);
    assert!(!node.children().any(|n| n.is_element()), "Unsupported markup in {:?}", node.attribute("name"));
    let mut text = String::with_capacity(raw.len());
    literal(raw, &mut text);
    validate(&text, node);
    text
}

fn literal(raw: &str, text: &mut String) {
    let mut chars = raw.chars();
    while let Some(c) = chars.next() {
        match c {
            '\\' => match chars.next() {
                Some(quote @ ('\'' | '"')) => text.push(quote),
                _ => panic!("Unsupported Android caption escape"),
            },
            '%' | '"' | '\0'..='\x1f' => panic!("Unsupported Android caption character: {c:?}"),
            _ => text.push(c),
        }
    }
}

fn validate(text: &str, node: roxmltree::Node<'_, '_>) {
    assert!(!text.is_empty() &&
        !text.starts_with(['@', '?']) && text.split_whitespace().collect::<Vec<_>>().join(" ") == text,
        "Unsupported Android caption for {:?}", node.attribute("name"));
}

// Android uses one indexed integer in the full folder state description.
fn count_template(node: roxmltree::Node<'_, '_>) -> String {
    assert!(!node.children().any(|n| n.is_element()), "Unsupported folder count markup");
    let (before, after) = node.text().unwrap_or_default().split_once("%1$d")
        .expect("Folder count requires one indexed integer");
    let mut text = String::new();
    literal(before, &mut text);
    text.push_str("%1$d");
    literal(after, &mut text);
    validate(&text, node);
    text
}

const XLIFF: &str = "urn:oasis:names:tc:xliff:document:1.2";

// The argument ID in this resource is itself translated in some catalogs.
// There is exactly one recipient list; accept its value, not an English ID.
fn recipient_template(node: roxmltree::Node<'_, '_>) -> String {
    let mut text = String::new();
    let mut found = false;
    for part in node.children() {
        if part.is_text() {
            literal(part.text().unwrap(), &mut text);
        } else {
            assert!(!found && part.has_tag_name((XLIFF, "g")) && part.children().count() == 1
                && part.first_child().is_some_and(|n| n.is_text() && n.text() == Some("%s")),
                "Invalid compact-recipient argument: {part:?}");
            found = true;
            text.push_str("%s");
        }
    }
    assert!(found, "Missing compact-recipient argument");
    validate(&text, node);
    text
}

// Verify the XLIFF identity against the Formatter argument index before
// encoding the (potentially reordered) author and date tokens.
fn reply_template(node: roxmltree::Node<'_, '_>, dated: bool) -> String {
    let (mut author, mut date) = (false, false);
    let mut text = String::new();
    for part in node.children() {
        if part.is_text() {
            literal(part.text().unwrap(), &mut text);
        } else if part.has_tag_name((XLIFF, "g")) {
            assert!(part.children().count() == 1 && part.first_child().is_some_and(|n| n.is_text()));
            match (dated, part.attribute("id"), part.text()) {
                (false, Some("sender"), Some("%s" | "%1$s")) |
                (true, Some("sender"), Some("%2$s")) if !author => { author = true; text.push_str("%a"); }
                (true, Some("sent_date"), Some("%1$s")) if !date => { date = true; text.push_str("%d"); }
                _ => panic!("Unexpected Android reply argument in {:?}", node.attribute("name")),
            }
        } else {
            panic!("Unexpected Android reply markup in {:?}", node.attribute("name"));
        }
    }
    assert!(author && date == dated, "Missing Android reply argument in {:?}", node.attribute("name"));
    validate(&text, node);
    text
}

type CaptionRow = [Option<String>; KEYS.len()];

fn read_captions(file: &Path, row: &mut CaptionRow) {
    let xml = fs::read_to_string(file).unwrap_or_else(|e| panic!("{}: {e}", file.display()));
    let doc = roxmltree::Document::parse(&xml).unwrap_or_else(|e| panic!("{}: {e}", file.display()));
    assert!(doc.root_element().has_tag_name("resources"), "Invalid catalog: {}", file.display());
    for node in doc.root_element().children().filter(|n| n.has_tag_name("string")) {
        if let Some(i) = KEYS.iter().position(|&key| node.attribute("name") == Some(key)) {
            let value = match KEYS[i] {
                "message_compose_reply_header_fmt" => reply_template(node, false),
                "message_compose_reply_header_fmt_with_date" => reply_template(node, true),
                "message_view_recipients_format" => recipient_template(node),
                "home_folder_unread_count" | "home_folder_starred_count" => count_template(node),
                _ => label(node),
            };
            assert!(row[i].replace(value).is_none(), "Duplicate caption in {}", file.display());
        }
    }
}

fn app_locale(directory: &str) -> Option<String> {
    if directory == "values" { return Some("en".into()); }
    let mut parts = directory.strip_prefix("values-")?.split('-');
    let lang = parts.next()?;
    if !(2..=3).contains(&lang.len()) || !lang.bytes().all(|b| b.is_ascii_lowercase()) { return None; }
    match parts.next() {
        None => Some(lang.to_owned()),
        Some(region) if parts.next().is_none() => {
            let region = region.strip_prefix('r')?;
            (region.len() == 2 && region.bytes().all(|b| b.is_ascii_uppercase()))
                .then(|| format!("{lang}-{region}"))
        }
        _ => None,
    }
}

// Android resolves these same resource references against its active locale.
fn sort_directions(file: &Path, rust: &mut String) {
    let xml = fs::read_to_string(file).expect("Read Inbox sort direction resources");
    let doc = roxmltree::Document::parse(&xml).expect("Parse Inbox sort direction resources");
    for array in doc.root_element().children().filter(|n| n.is_element()) {
        assert!(array.has_tag_name("string-array"));
        let field = array.attribute("name").and_then(|n| n.strip_prefix("inbox_sort_")).expect("Sort field");
        assert!(field.bytes().all(|c| c.is_ascii_lowercase()));
        let mut items = array.children().filter(|n| n.is_element()).map(|n| {
            assert!(n.has_tag_name("item"));
            let key = n.text().and_then(|s| s.trim().strip_prefix("@string/")).expect("Sort resource reference");
            KEYS.iter().position(|&name| name == key).unwrap_or_else(|| panic!("Unknown sort caption: {key}"))
        });
        let pair = [items.next().expect("Ascending caption"), items.next().expect("Descending caption")];
        assert!(items.next().is_none(), "Unexpected extra caption for {field}");
        writeln!(rust, "pub(super) const SORT_{}: [usize; 2] = {pair:?};", field.to_ascii_uppercase()).unwrap();
    }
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
        let mut row = std::array::from_fn(|_| None);
        read_captions(&file, &mut row);
        if row.iter().any(Option::is_some) {
            rows.insert(entry.file_name().into_string().expect("Catalog language ID"), row);
        }
    }
    let english = rows.get("en").expect("English Mail catalog").each_ref()
        .map(|label| label.as_deref().expect("English Mail caption"));
    let mut rust = format!("pub(super) const DEFAULT: [&str; {}] = {english:?};\n", KEYS.len());
    let resources = PathBuf::from(env::var_os("CARGO_MANIFEST_DIR").unwrap()).join("../../android/app/src/main/res");
    println!("cargo:rerun-if-changed={}", resources.display());
    sort_directions(&resources.join("values/inbox_sort_directions.xml"), &mut rust);
    for entry in fs::read_dir(resources).expect("Read Mail app resources") {
        let entry = entry.unwrap();
        let Some(id) = app_locale(&entry.file_name().to_string_lossy()) else { continue };
        let mut app = std::array::from_fn(|_| None);
        for file in fs::read_dir(entry.path()).unwrap() {
            let file = file.unwrap().path();
            if file.extension().is_some_and(|ext| ext == "xml") { read_captions(&file, &mut app); }
        }
        if !app.iter().any(Option::is_some) { continue; }
        let row = rows.entry(id).or_insert_with(|| std::array::from_fn(|_| None));
        for (i, value) in app.into_iter().enumerate() {
            if let Some(value) = value {
                if let Some(shared) = &row[i] {
                    assert_eq!(shared, &value, "Conflicting caption {} in {}", KEYS[i], entry.path().display());
                } else {
                    row[i] = Some(value);
                }
            }
        }
    }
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
