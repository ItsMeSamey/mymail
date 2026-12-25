use crate::{Result, build, packaged::{LIBRARY, copy_verified, verified}, runtime_dir, source};
use roxmltree::{Document, Node};
use serde_json::Value;
use std::{
    collections::{BTreeMap, BTreeSet, HashSet}, ffi::{OsStr, OsString}, fs,
    io::{self, Write}, os::unix::ffi::OsStrExt, path::{Path, PathBuf},
    process::{Command, Stdio},
};
use tempfile::Builder;

const LANGUAGES: [&str; 2] = ["java", "kotlin"];
const SHARED_LABELS: [&str; 6] = [
    "in_progress", "native_theme_title", "native_theme_system", "native_theme_light",
    "native_theme_dark", "native_dropdown_previous_option",
];
const RETIRED: [&str; 5] = [
    "global_settings_messageview_visible_refile_actions_summary",
    "global_settings_messageview_visible_refile_actions_title",
    "messageview_visible_refile_actions_entries", "special_folders_retry", "storage_total_a11y",
];
const DEFAULT_ONLY: [&str; 2] = ["check_mail_action", "message_list_state_unread_message_description"];
const ACTIONS: [(&str, &str); 4] = [
    ("common_ok", "okay_action"), ("common_cancel", "cancel_action"),
    ("common_delete", "delete_action"), ("common_select", "swipe_action_select"),
];
const XLIFF: &str = "urn:oasis:names:tc:xliff:document:1.2";
const XML: &str = "http://www.w3.org/XML/1998/namespace";
const DECLARATION: &str = "<?xml version='1.0' encoding='utf-8'?>\n";
type Catalogs = BTreeMap<String, PathBuf>;

fn shared_only(key: &str, locale: &str) -> bool {
    match key {
        "message_list_state_read_message_description" => matches!(locale, "br" | "ro" | "ru"),
        "message_list_state_active_new_message_description"
        | "message_list_state_active_unread_message_description" => locale == "el",
        "message_list_state_selected_read_message_description" => matches!(locale, "el" | "sq"),
        "openpgp_key_created" | "openpgp_key_title" | "openpgp_key_using"
        | "openpgp_key_using_no_name" => locale == "zh",
        _ => false,
    }
}

fn catalog_paths(ui: &Path, scratch: &Path) -> Result<(Catalogs, Catalogs)> {
    let git = || {
        let mut cmd = Command::new("git");
        cmd.arg("-C").arg(ui).env("GIT_NO_LAZY_FETCH", "1").env("GIT_ALLOW_PROTOCOL", "");
        cmd
    };
    // The source resolver verified this index against the pin.
    let result = git().args(["ls-files", "-z", "--", ":(glob)translations/*/strings.xml",
            ":(glob)app/mail/translations/*/strings.xml"]).output()?;
    if !result.status.success() {
        return Err(format!("Cannot list pinned translation catalogs in {}: {}",
            ui.display(), String::from_utf8_lossy(&result.stderr)).into());
    }
    let mut common = Catalogs::new();
    let mut product = Catalogs::new();
    let mut missing = Vec::new();
    for name in result.stdout.split(|byte| *byte == 0).filter(|part| !part.is_empty()) {
        let relative = Path::new(OsStr::from_bytes(name));
        let mut path = ui.join(relative);
        if !path.is_file() {
            missing.extend_from_slice(name);
            missing.push(0);
            path = scratch.join(relative);
        }
        let catalogs = if relative.starts_with("translations") { &mut common } else { &mut product };
        let locale = relative.parent().and_then(Path::file_name)
            .and_then(OsStr::to_str).ok_or("Invalid locale in pinned SDK index")?;
        catalogs.insert(locale.to_owned(), path);
    }
    if !product.contains_key("en") || product.keys().any(|locale| !common.contains_key(locale)) {
        return Err("The pinned SDK needs a default Mail catalog and a Common catalog for each Mail locale".into());
    }
    if !missing.is_empty() {
        // Extract skipped files without populating the SDK worktree.
        let mut flag = OsString::from("--prefix=");
        flag.push(scratch);
        flag.push("/");
        let mut child = git().args(["checkout-index", "--ignore-skip-worktree-bits"])
            .arg(flag).args(["-z", "--stdin"]).stdin(Stdio::piped()).spawn()?;
        let written = child.stdin.take().expect("piped stdin").write_all(&missing);
        if !child.wait()?.success() {
            return Err(format!("Cannot read the pinned translation catalogs from {}. Supply a complete checkout of the pinned SDK with --ui-source.", ui.display()).into());
        }
        written?;
    }
    Ok((common, product))
}

fn directory_entries(path: &Path) -> Result<Vec<PathBuf>> {
    match fs::read_dir(path) {
        Ok(entries) => Ok(entries.map(|entry| entry.map(|value| value.path())).collect::<io::Result<_>>()?),
        Err(e) if matches!(e.kind(), io::ErrorKind::NotFound | io::ErrorKind::NotADirectory) => Ok(Vec::new()),
        Err(e) => Err(e.into()),
    }
}

fn previous_files(out: &Path, prefix: &str, name: &str) -> Result<BTreeSet<PathBuf>> {
    let mut previous = BTreeSet::new();
    for path in directory_entries(out)? {
        if path.file_name().is_some_and(|part| part.as_bytes().starts_with(prefix.as_bytes())) && path.is_dir() {
            let candidate = path.join(name);
            match candidate.symlink_metadata() {
                Ok(_) => { previous.insert(candidate); }
                Err(e) if e.kind() == io::ErrorKind::NotFound => {}
                Err(e) => return Err(e.into()),
            }
        }
    }
    Ok(previous)
}

fn locale_dir(locale: &str) -> String {
    if locale == "en" { "values".into() } else { format!("values-{}", locale.replacen('-', "-r", 1)) }
}

fn escape(out: &mut String, value: &str, attribute: bool) {
    for ch in value.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' if attribute => out.push_str("&quot;"),
            '\r' if attribute => out.push_str("&#13;"),
            '\n' if attribute => out.push_str("&#10;"),
            '\t' if attribute => out.push_str("&#09;"),
            _ => out.push(ch),
        }
    }
}

fn resource_type(node: Node<'_, '_>) -> String {
    if let Some(kind) = node.attribute("type") { return kind.to_owned(); }
    if let Some(namespace) = node.tag_name().namespace() {
        format!("{{{namespace}}}{}", node.tag_name().name())
    } else {
        node.tag_name().name().to_owned()
    }
}

// Keep ElementTree's output order, mixed text/tails and namespace spelling.
#[derive(Default)]
struct Namespaces<'a>(BTreeMap<&'a str, String>);
impl<'a> Namespaces<'a> {
    fn add(&mut self, namespace: Option<&'a str>) {
        if let Some(uri) = namespace {
            let count = self.0.len();
            self.0.entry(uri).or_insert_with(|| match uri {
                XML => "xml".into(),
                "http://www.w3.org/1999/xhtml" => "html".into(),
                "http://www.w3.org/1999/02/22-rdf-syntax-ns#" => "rdf".into(),
                "http://schemas.xmlsoap.org/wsdl/" => "wsdl".into(),
                "http://www.w3.org/2001/XMLSchema" => "xs".into(),
                "http://www.w3.org/2001/XMLSchema-instance" => "xsi".into(),
                "http://purl.org/dc/elements/1.1/" => "dc".into(),
                XLIFF => "xliff".into(),
                _ => format!("ns{count}"),
            });
        }
    }
    fn element(&mut self, node: Node<'a, '_>) {
        self.add(node.tag_name().namespace());
        for attr in node.attributes() { self.add(attr.namespace()); }
    }
    fn write_name(&self, out: &mut String, namespace: Option<&str>, local: &str) {
        if let Some(uri) = namespace {
            out.push_str(&self.0[uri]);
            out.push(':');
        }
        out.push_str(local);
    }
}

fn plain_string(node: Node<'_, '_>) -> bool { node.tag_name().namespace().is_none() && node.has_tag_name("string") }

fn write_text_until_element<'a, 'input: 'a>(
    out: &mut String, nodes: impl Iterator<Item = Node<'a, 'input>>,
) {
    for node in nodes.take_while(|node| !node.is_element()) {
        if node.is_text() { escape(out, node.text().unwrap_or_default(), false); }
    }
}

fn open_element(
    out: &mut String, names: &Namespaces<'_>, node: Node<'_, '_>, rename: Option<&str>, root: bool,
) {
    out.push('<');
    names.write_name(out, node.tag_name().namespace(), node.tag_name().name());
    if root {
        let mut declarations: Vec<_> = names.0.iter().filter(|(uri, _)| **uri != XML).collect();
        declarations.sort_by(|a, b| a.1.cmp(b.1));
        for (uri, prefix) in declarations {
            out.push_str(" xmlns:");
            out.push_str(prefix);
            out.push_str("=\"");
            escape(out, uri, true);
            out.push('"');
        }
    }
    for attr in node.attributes() {
        out.push(' ');
        names.write_name(out, attr.namespace(), attr.name());
        out.push_str("=\"");
        let value = if attr.namespace().is_none() && attr.name() == "name" {
            rename.unwrap_or(attr.value())
        } else { attr.value() };
        escape(out, value, true);
        out.push('"');
    }
}

fn close_element(out: &mut String, names: &Namespaces<'_>, node: Node<'_, '_>) {
    out.push_str("</");
    names.write_name(out, node.tag_name().namespace(), node.tag_name().name());
    out.push('>');
}

fn write_element(out: &mut String, names: &Namespaces<'_>, node: Node<'_, '_>, rename: Option<&str>) {
    open_element(out, names, node, rename, false);
    if !node.children().any(|child| child.is_element() || child.is_text()) {
        out.push_str(" />");
        return;
    }
    out.push('>');
    for child in node.children() {
        if child.is_element() { write_element(out, names, child, None); }
        else if child.is_text() { escape(out, child.text().unwrap_or_default(), false); }
    }
    close_element(out, names, node);
}

fn generate_shared_labels(common: &Catalogs, out: &Path) -> Result<()> {
    for previous in previous_files(out, "values", "shared_labels.xml")? { fs::remove_file(previous)?; }
    for (locale, catalog) in common {
        let catalog = fs::read_to_string(catalog)?;
        let xml = Document::parse(&catalog)?;
        let mut output = String::from(DECLARATION);
        output.push_str("<resources>");
        let mut count = 0;
        for label in xml.root_element().children().filter(|node| plain_string(*node)) {
            let Some(key) = label.attribute("name").filter(|key| SHARED_LABELS.contains(key)) else { continue };
            count += 1;
            output.push_str("<string name=\"email_shared_");
            output.push_str(key);
            output.push('"');
            let mut text = String::new();
            write_text_until_element(&mut text, label.children());
            if text.is_empty() { output.push_str(" />"); }
            else {
                output.push('>');
                output.push_str(&text);
                output.push_str("</string>");
            }
        }
        if locale == "en" && count != SHARED_LABELS.len() {
            return Err("Missing default shared accessibility or theme label".into());
        }
        if count != 0 {
            output.push_str("</resources>");
            let directory = out.join(locale_dir(locale));
            fs::create_dir_all(&directory)?;
            fs::write(directory.join("shared_labels.xml"), output)?;
        }
    }
    Ok(())
}

fn generate_product_resources(common: &Catalogs, product: &Catalogs, mail: &Path, out: &Path) -> Result<()> {
    let mut previous = previous_files(out, "values-", "mail_product.xml")?;
    let res = mail.join("android/app/src/main/res");
    for (locale, path) in product {
        let directory = locale_dir(locale);
        let mut local = HashSet::new();
        for path in directory_entries(&res.join(&directory))? {
            if !path.file_name().is_some_and(|name| name.as_bytes().ends_with(b".xml")) { continue; }
            let input = fs::read_to_string(path)?;
            let doc = Document::parse(&input)?;
            for node in doc.root_element().children().filter(Node::is_element) {
                local.insert((resource_type(node), node.attribute("name").map(str::to_owned)));
            }
        }
        let input = fs::read_to_string(path)?;
        let input_common = fs::read_to_string(&common[locale])?;
        let doc = Document::parse(&input)?;
        let shared = Document::parse(&input_common)?;
        let root = doc.root_element();
        let mut elements = Vec::new();
        for node in root.children().filter(Node::is_element) {
            if !(plain_string(node) && ACTIONS.iter().any(|&(_, id)| node.attribute("name") == Some(id))) {
                elements.push((node, None));
            }
        }
        for node in shared.root_element().children().filter(|node| plain_string(*node)) {
            if let Some(&(_, id)) = ACTIONS.iter().find(|&&(key, _)| node.attribute("name") == Some(key)) {
                elements.push((node, Some(id)));
            }
        }
        let mut selected = Vec::new();
        for (node, rename) in elements {
            let key = rename.or_else(|| node.attribute("name"))
                .ok_or_else(|| format!("Missing resource name in {}", path.display()))?;
            if RETIRED.contains(&key) || (locale != "en" && DEFAULT_ONLY.contains(&key)) ||
                shared_only(key, locale) || local.contains(&(resource_type(node), Some(key.to_owned()))) {
                continue;
            }
            selected.push((node, rename));
        }
        if selected.is_empty() && locale != "en" { continue; }
        let mut names = Namespaces::default();
        names.element(root);
        for (node, _) in &selected {
            for child in node.descendants().filter(Node::is_element) { names.element(child); }
        }
        let mut output = String::from(DECLARATION);
        open_element(&mut output, &names, root, None, true);
        let mut text = String::new();
        write_text_until_element(&mut text, root.children());
        if text.is_empty() && selected.is_empty() { output.push_str(" />"); }
        else {
            output.push('>');
            output.push_str(&text);
            for (node, rename) in selected {
                write_element(&mut output, &names, node, rename);
                write_text_until_element(&mut output, std::iter::successors(node.next_sibling(), |sibling| sibling.next_sibling()));
            }
            close_element(&mut output, &names, root);
        }
        let filename = if locale == "en" { "mail_product_english.xml" } else { "mail_product.xml" };
        let destination = out.join(directory).join(filename);
        fs::create_dir_all(destination.parent().expect("resource directory"))?;
        fs::write(&destination, output)?;
        previous.remove(&destination);
    }
    for stale in previous { fs::remove_file(stale)?; }
    Ok(())
}

fn generate_resources(ui: &Path, mail: &Path, out: &Path) -> Result<()> {
    let scratch = Builder::new().prefix("mail-sdk-catalogs-").tempdir()?;
    let (common, product) = catalog_paths(ui, scratch.path())?;
    generate_product_resources(&common, &product, mail, out)?;
    generate_shared_labels(&common, out)
}

fn object<'a>(value: &'a Value, key: &str) -> Result<&'a serde_json::Map<String, Value>> {
    value.get(key).and_then(Value::as_object).ok_or_else(|| format!("Expected object in release field {key}").into())
}
fn array<'a>(value: &'a Value, key: &str) -> Result<&'a [Value]> {
    value.get(key).and_then(Value::as_array).map(Vec::as_slice).ok_or_else(|| format!("Expected array in release field {key}").into())
}
fn field<'a>(value: &'a Value, key: &str) -> Result<&'a str> {
    value.get(key).and_then(Value::as_str).ok_or_else(|| format!("Expected string in release field {key}").into())
}
fn entry_text(value: &Value) -> Result<&str> {
    value.as_str().ok_or_else(|| "Expected a string in the release manifest".into())
}

fn generate_bindings(ui: &Path, engine: &Path, mail: &Path, out: &Path, release: &Value) -> Result<()> {
    fs::create_dir_all(out)?;
    let scratch = Builder::new().prefix(".bindings-").tempdir_in(out)?;
    let stage = scratch.path();
    for lang in LANGUAGES {
        let target = out.join(lang);
        match target.symlink_metadata() {
            Ok(meta) if !meta.is_dir() => return Err(format!("Expected a generated binding directory: {}", target.display()).into()),
            Ok(_) => {}
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(e.into()),
        }
        fs::create_dir(stage.join(lang))?;
    }
    for (destination, entry) in object(release, "bindings")? {
        let (lang, tail) = destination.split_once('/').unwrap_or((destination, ""));
        if !LANGUAGES.contains(&lang) || tail.split('/').any(|part| matches!(part, "" | "." | "..")) {
            return Err(format!("Invalid binding destination: {destination}").into());
        }
        copy_verified(&ui.join(field(entry, "source")?), &stage.join(destination), field(entry, "sha256")?)?;
    }
    generate_resources(ui, mail, &out.join("res"))?;
    for (source, entry) in object(release, "legal")? {
        let root = if entry.get("repository").and_then(Value::as_str) == Some("native-ui") { engine } else { ui };
        let path = root.join(source);
        let hash = field(entry, "sha256")?;
        verified(&path, hash)?;
        if entry.get("existing").is_some() {
            verified(&mail.join(field(entry, "existing")?), hash)?;
        } else {
            copy_verified(&path, &out.join("assets").join(field(entry, "asset")?), hash)?;
        }
    }

    // Same-filesystem renames, reversing completed moves if publication fails.
    let mut rollback = Vec::new();
    let publish = (|| -> Result<()> {
        for lang in LANGUAGES {
            let target = out.join(lang);
            let previous = stage.join(format!("old-{lang}"));
            if target.exists() {
                fs::rename(&target, &previous)?;
                rollback.push((previous, target.clone()));
            }
            let staged = stage.join(lang);
            fs::rename(&staged, &target)?;
            rollback.push((target, staged));
        }
        Ok(())
    })();
    if let Err(error) = publish {
        let mut errors = Vec::new();
        for (from, to) in rollback.into_iter().rev() {
            if let Err(e) = fs::rename(&from, &to) {
                errors.push(format!("{} -> {}: {e}", from.display(), to.display()));
            }
        }
        if !errors.is_empty() {
            let retained = scratch.keep();
            return Err(format!("{error}; binding rollback failed (preserved {}): {}",
                retained.display(), errors.join("; ")).into());
        }
        return Err(error);
    }
    Ok(())
}

#[derive(Default)]
struct Args {
    target: Option<String>,
    out: Option<PathBuf>,
    ui_source: Option<PathBuf>,
    engine_source: Option<PathBuf>,
    offline: bool,
    arm64_only: bool,
    distribution: Option<PathBuf>,
    toolchain: Option<PathBuf>,
    sdk: Option<PathBuf>,
}

fn arg_path(path: &Path) -> Result<String> {
    path.to_str().map(str::to_owned).ok_or_else(|| format!("Non-UTF-8 argument path: {}", path.display()).into())
}

fn generate_libraries(mail: &Path, out: &Path, release: &Value, args: &Args) -> Result<()> {
    // Development artifacts are always built locally from the locked source graph.
    // A prebuilt library must go through the full registered release checks.
    let development = args.target.as_deref() == Some("debug-jni");
    if development {
        if args.distribution.is_some() { return Err("Debug source builds cannot reuse a distribution".into()); }
    } else {
        crate::packaged::require_producer_inputs(object(release, "inputs")?.iter().map(|(name, hash)| (name.as_str(), hash.as_str().unwrap_or_default())))?;
        for (source, checksum) in object(release, "inputs")? {
            verified(&mail.join(source), entry_text(checksum)?)?;
        }
    }
    let rules = fs::read_to_string(mail.join("android/app/proguard-rules.pro"))?;
    let lines: HashSet<_> = rules.lines().collect();
    for rule in array(release, "keep")? {
        if !lines.contains(entry_text(rule)?) { return Err("Missing native runtime shrinker rules".into()); }
    }
    let scratch = Builder::new().prefix("mail-android-runtime-").tempdir()?;
    let android = object(release, "android")?;
    if args.arm64_only && !android.contains_key("arm64-v8a") {
        return Err("Missing arm64-v8a runtime entry".into());
    }
    let selected_abis = || android.keys().filter(|abi| !args.arm64_only || abi.as_str() == "arm64-v8a");
    let libraries = if let Some(libraries) = args.distribution.as_deref() {
        libraries
    } else {
        let toolchain = if let Some(path) = &args.toolchain {
            path.clone()
        } else {
            let ndk = std::env::var_os("ANDROID_NDK_HOME").filter(|value| !value.is_empty()).map(PathBuf::from)
                .or_else(|| args.sdk.as_ref().map(|sdk| sdk.join("ndk/27.3.13750724")))
                .ok_or("Install Android NDK r27d and supply --sdk, ANDROID_NDK_HOME or --toolchain")?;
            ndk.join("toolchains/llvm/prebuilt/linux-x86_64")
        };
        if !toolchain.join("bin/clang").is_file() {
            return Err(format!("Missing NDK r27d toolchain at {}", toolchain.display()).into());
        }
        let mut command = Vec::new();
        if args.offline { command.push("--offline".into()); }
        for (option, path) in [("--mail-source", mail),
            ("--toolchain", &toolchain), ("--out", scratch.path())] {
            command.extend([option.into(), arg_path(path)?]);
        }
        for component in array(release, "components")? {
            command.extend(["--component".into(), entry_text(component)?.into()]);
        }
        for abi in selected_abis() {
            command.extend(["--abi".into(), abi.clone()]);
            build::run(&command)?;
            command.truncate(command.len() - 2);
        }
        scratch.path()
    };
    if development {
        // build::run already checked JNI exports, dynamic linkage, architecture
        // and page alignment. Verify each staged copy against its source bytes.
        for abi in selected_abis() {
            let source = libraries.join(abi).join(LIBRARY);
            copy_verified(&source, &out.join(abi).join(LIBRARY), &crate::packaged::digest(&source)?)?;
        }
        return Ok(());
    }
    // Fail before publication if even one registered ABI is missing or altered.
    for (abi, checksum) in android {
        verified(&libraries.join(abi).join(LIBRARY), entry_text(checksum)?)?;
    }
    for (abi, checksum) in android {
        copy_verified(&libraries.join(abi).join(LIBRARY), &out.join(abi).join(LIBRARY), entry_text(checksum)?)?;
    }
    Ok(())
}

pub fn run(argv: &[String]) -> Result<()> {
    const USAGE: &str = "Usage: generate {bindings|jni|debug-jni} --out OUT [--ui-source PATH] [--engine-source PATH] [--offline] [--arm64-only] [--distribution PATH] [--toolchain PATH] [--sdk PATH]";
    let mut argv = argv.iter().map(String::as_str);
    let mut args = Args::default();
    while let Some(raw) = argv.next() {
        let (name, inline) = raw.split_once('=').map_or((raw, None), |(k, v)| (k, Some(v)));
        match name {
            "-h" | "--help" if inline.is_none() => { println!("{USAGE}"); return Ok(()); }
            "--arm64-only" if inline.is_none() => args.arm64_only = true,
            "--offline" if inline.is_none() => args.offline = true,
            "--out" | "--ui-source" | "--engine-source" | "--distribution" | "--toolchain" | "--sdk" => {
                let value = inline.or_else(|| argv.next().filter(|arg| !arg.starts_with('-')))
                    .ok_or_else(|| format!("Expected a path after {name}"))?;
                let slot = match name {
                    "--out" => &mut args.out,
                    "--ui-source" => &mut args.ui_source,
                    "--engine-source" => &mut args.engine_source,
                    "--distribution" => &mut args.distribution,
                    "--toolchain" => &mut args.toolchain,
                    "--sdk" => &mut args.sdk,
                    _ => unreachable!(),
                };
                *slot = Some(PathBuf::from(if value.is_empty() { "." } else { value }));
            }
            "bindings" | "jni" | "debug-jni" if inline.is_none() && args.target.is_none() => args.target = Some(name.into()),
            _ => return Err(format!("Unexpected generate argument: {raw}\n{USAGE}").into()),
        }
    }
    let target = args.target.as_deref().ok_or(USAGE)?;
    if args.arm64_only && target != "debug-jni" {
        return Err("--arm64-only requires debug-jni".into());
    }
    let out = args.out.as_deref().ok_or(USAGE)?;
    let script = runtime_dir();
    let release = serde_json::from_slice(&fs::read(script.join("artifacts.json"))?)?;
    let mail = script.parent().and_then(Path::parent).ok_or("Cannot locate Mail repository")?;
    if target == "bindings" {
        let ui = source::resolve(args.ui_source.as_deref(), args.offline, "source.json")?;
        let engine = source::resolve(args.engine_source.as_deref(), args.offline, "engine.json")?;
        generate_bindings(&ui, &engine, mail, out, &release)
    } else {
        generate_libraries(mail, out, &release, &args)
    }
}

#[cfg(test)]
#[path = "generate_tests.rs"]
mod tests;

#[cfg(test)]
#[path = "binding_tests.rs"]
mod binding_tests;
