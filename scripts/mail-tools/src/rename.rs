// SPDX-License-Identifier: Apache-2.0
//! Plan/apply the local namespace migration; dry run unless explicitly requested.
use crate::{Exit, Result, repo_root};
use regex::{Captures, Regex};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{collections::{BTreeMap, BTreeSet}, fs, path::{Path, PathBuf}, process::Command};

macro_rules! re {
    ($pattern:literal) => {{
        static PATTERN: std::sync::OnceLock<Regex> = std::sync::OnceLock::new();
        PATTERN.get_or_init(|| Regex::new($pattern).expect("valid static rename pattern"))
    }};
}

const PACKAGE_MAP: &[(&str, &str)] = &[
    ("net.thunderbird", "app.smallthings.email"),
    ("app.k9mail", "app.smallthings.email.compat"),
    ("com.fsck.k9", "app.smallthings.email.legacy"),
];
const MODULE_MAP: &[(&str, &str)] = &[
    ("app-thunderbird", "app-email"),
    ("appThunderbird", "appEmail"),
    ("feature/widget/message-list-glance", "feature/widget/message-list-native"),
    (":feature:widget:message-list-glance", ":feature:widget:message-list-native"),
    ("projects.feature.widget.messageListGlance", "projects.feature.widget.messageListNative"),
    ("core/ui/compose/common", "core/ui/native/common"),
    ("projects.core.ui.compose.common", "projects.core.ui.native.common"),
    (":core:ui:compose:common", ":core:ui:native:common"),
];
const PROTECTED_ROOTS: &[&str] = &[
    "third_party/", "docs/visual-parity/", "docs/verification/", "docs/bugs/",
    "docs/reviews/", "docs/council/",
];
const WIRE_TOKENS: &[&str] = &[
    "k9settings", "k9mail_settings", ".k9s", "application/x-k9settings",
    "application/vnd.k9mail", "x-k9mail", "X-K9mail", "X-K9-Mail", "K9LOCAL:",
    "k9mail-signature", "net_thunderbird_android", "fallback.k9mail.app", "ehlo.thunderbird.net",
];

fn basename(path: &str) -> &str {
    path.rsplit('/').next().unwrap_or(path)
}

fn suffix(path: &str) -> &str {
    let name = basename(path);
    match name.rfind('.') {
        Some(i) if i > 0 && i + 1 < name.len() => &name[i..],
        _ => "",
    }
}

fn code(path: &str) -> bool {
    matches!(suffix(path), ".kt" | ".java" | ".kts" | ".gradle" | ".pro")
}

fn protected_root(path: &str) -> bool {
    PROTECTED_ROOTS.iter().any(|prefix| path.starts_with(prefix))
}

fn legal_name(path: &str) -> bool {
    re!(r"(?i)license|licence|notice|copying|copyright").is_match(basename(path))
}

fn external_directory(path: &str) -> bool {
    path.starts_with("net/thunderbird/components/") || path.contains("/net/thunderbird/components/")
}

fn is_protected(path: &str) -> bool {
    matches!(path,
        "scripts/mail-tools/src/rename.rs" | "scripts/mail-tools/src/rename_tests.rs"
        | "scripts/rename-fork.py" | "scripts/test_rename_fork.py"
        | "docs/VISUAL_PARITY.md" | "docs/UPSTREAM_BUGS.md" | "docs/FORK_PROVENANCE.md"
        | "docs/fork/oauth-profiles.md" | "crates/android-runtime/engine.json"
        | "crates/android-runtime/artifacts.json" | "crates/android-runtime/components.json")
        || protected_root(path)
        || (!path.contains("/META-INF/services/")
            && re!(r"(?:^|/)(?:test|commonTest|androidTest|jvmTest|testFixtures)/(?:resources|assets)/").is_match(path))
        || external_directory(path)
        || (!code(path) && legal_name(path))
        || path.starts_with("docs/engineering/adr/")
        || path.ends_with("source.json")
        || path.ends_with("verification-metadata.xml")
}

fn is_text_source(path: &str) -> bool {
    matches!(suffix(path), ".kt" | ".kts" | ".java" | ".xml" | ".pro" | ".properties"
        | ".toml" | ".gradle" | ".md" | ".txt" | ".json" | ".yaml" | ".yml" | ".sh"
        | ".py" | ".html" | ".css" | ".js" | ".svg" | ".csv" | ".cfg" | ".conf" | ".rules")
        || matches!(basename(path), ".gitignore" | ".gitattributes" | "gradlew" | "Dockerfile")
        || path.contains("/META-INF/services/")
}

// Implement the original zero-width right-hand package boundary without consuming it.
fn replace_package(value: &str, old: &str, new: &str) -> String {
    let mut result = String::new();
    let mut last = 0;
    for (offset, _) in value.match_indices(old) {
        let end = offset + old.len();
        if value[end..].chars().next().is_none_or(|c| {
            ".$/:;\"')".contains(c) || c.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&c)
        }) {
            result.push_str(&value[last..offset]);
            result.push_str(new);
            last = end;
        }
    }
    result.push_str(&value[last..]);
    result
}

fn word(c: char) -> bool {
    c == '_' || c.is_alphanumeric()
}

fn rewrite_plain(value: &str) -> String {
    let mut value = value.to_owned();
    for &(old, new) in PACKAGE_MAP {
        value = replace_package(&value, old, new);
        value = value.replace(&format!("{}/", old.replace('.', "/")), &format!("{}/", new.replace('.', "/")));
    }
    for &(_, prefix) in PACKAGE_MAP {
        for prior in ["compose", "native"] {
            value = value.replace(&format!("{prefix}.core.ui.{prior}.common"), &format!("{prefix}.core.ui.nativeui.common"));
            let prefix = prefix.replace('.', "/");
            value = value.replace(&format!("{prefix}/core/ui/{prior}/common"), &format!("{prefix}/core/ui/nativeui/common"));
        }
    }
    for &(old, new) in MODULE_MAP {
        value = value.replace(old, new);
    }
    for (old, new) in [
        ("Thunderbird", "Email"), ("THUNDERBIRD", "EMAIL"), ("K-9 Mail", "Email"),
        ("K9 Mail", "Email"), ("K-9", "Email"), ("K9Mail", "LegacyMail"), ("K9MAIL", "LEGACY_MAIL"),
    ] {
        value = value.replace(old, new);
    }
    let mut renamed = String::new();
    let mut last = 0;
    for (start, _) in value.match_indices("K9") {
        let end = start + 2;
        if value[..start].chars().next_back().is_none_or(|c| !word(c))
            && value[end..].chars().next().is_none_or(|c| c.is_ascii_uppercase() || c == '_' || !word(c))
        {
            renamed.push_str(&value[last..start]);
            renamed.push_str("LegacyMail");
            last = end;
        }
    }
    renamed.push_str(&value[last..]);
    renamed.replace("thunderbird", "email")
        .replace(r#"android:scheme="k9mail""#, r#"android:scheme="${applicationId}""#)
        .replace("k9mail", "compat")
}

fn destination(path: &str) -> String {
    if is_protected(path) {
        if legal_name(path) && !protected_root(path) && !path.starts_with("docs/") && !external_directory(path) {
            return match path.rsplit_once('/') {
                Some((parent, name)) => format!("{}/{name}", rewrite_plain(parent)),
                None => path.to_owned(),
            };
        }
        return path.to_owned();
    }
    if path.contains("net/thunderbird/components/") {
        return path.to_owned();
    }
    rewrite_plain(path)
}

fn external_symbols<'a>(texts: impl IntoIterator<Item = &'a str>) -> BTreeSet<String> {
    texts.into_iter().flat_map(|text| {
        re!(r"(?m)^\s*import\s+net\.thunderbird\.components\.([\w.]+)(?:\s+as\s+(\w+))?")
            .captures_iter(text)
            .filter_map(|m| {
                let symbol = m.get(2).map_or_else(|| m[1].rsplit('.').next().unwrap(), |m| m.as_str());
                (rewrite_plain(symbol) != symbol).then(|| symbol.to_owned())
            })
    }).collect()
}

#[derive(Default)]
struct Protections {
    values: Vec<String>,
    reasons: BTreeSet<&'static str>,
}

impl Protections {
    fn stash(&mut self, value: &str, reason: &'static str) -> String {
        if rewrite_plain(value) != value {
            self.reasons.insert(reason);
        }
        let token = format!("\u{e000}{}\u{e001}", self.values.len());
        self.values.push(value.to_owned());
        token
    }

    fn replace(&mut self, regex: &Regex, text: &str, reason: &'static str) -> String {
        regex.replace_all(text, |m: &Captures<'_>| self.stash(&m[0], reason)).into_owned()
    }

    fn restore(self, mut text: String) -> (String, BTreeSet<&'static str>) {
        for (index, value) in self.values.iter().enumerate().rev() {
            text = text.replace(&format!("\u{e000}{index}\u{e001}"), value);
        }
        (text, self.reasons)
    }
}

fn quoted() -> &'static Regex {
    re!(r#""(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'"#)
}

fn legal_text() -> &'static Regex {
    re!(r"(?i)copyright|spdx-|licensed under|licen[cs]e|all rights reserved")
}

fn profile_path(path: &str) -> bool {
    let name = basename(path);
    (re!(r"(?i)oauth").is_match(path)
        && re!(r"(?i)config|profile|client|authentication|resolver").is_match(path))
        || re!(r"(?i)user.?agent|client.?identity|protocol.?identity|client.?profile|imap.?client.?info").is_match(name)
        || matches!(name, "K9.kt" | "LegacyMail.kt" | "ClientIdPreset.kt" | "ClientIdPreference.kt"
            | "ClientIdentityResolutionTest.kt" | "RealImapConnectionTest.kt"
            | "IncomingServerSettingsViewModelTest.kt" | "AccountServerSettingsUpdaterTest.kt"
            | "DefaultFeatureFlagCatalogJsonParserTest.kt" | "CatalogValidator.kt"
            | "WeblateConfig.kt" | "CreateComponent.kt")
}

fn rewrite_text(path: &str, input: &str, symbols: &BTreeSet<String>) -> (String, BTreeSet<&'static str>) {
    let mut saved = Protections::default();
    let imported = external_symbols([input]);
    let symbols: Vec<_> = symbols.intersection(&imported).map(|s| regex::escape(s)).collect();
    let mut text = re!(r#"(?s)(<string\b[^>]*\bname="onboarding_welcome_developed_by"[^>]*>).*?(</string>)"#)
        .replace_all(input, "$1$2").into_owned();

    if re!(r"(?:^|/)(?:test|commonTest|androidTest|jvmTest|testFixtures)/").is_match(path) {
        text = quoted().replace_all(&text, |m: &Captures<'_>| {
            if re!(r#"(?i)\.(?:eml|mbox|txt|html|json|xml|csv)(?:["']|$)|(?:User-Agent|X-Mailer|Message-ID|From|To|Subject):"#).is_match(&m[0]) {
                saved.stash(&m[0], "test fixture reference or protocol content")
            } else { m[0].to_owned() }
        }).into_owned();
    }
    text = re!(r"(?s)/\*.*?\*/|<!--.*?-->").replace_all(&text, |m: &Captures<'_>| {
        if legal_text().is_match(&m[0]) { saved.stash(&m[0], "legal comment") } else { m[0].to_owned() }
    }).into_owned();

    // Keep the original line terminators, including Unicode separators.
    let mut lines = String::with_capacity(text.len());
    let mut start = 0;
    let mut legal_line = |line: &str| {
        if !legal_text().is_match(line) {
            lines.push_str(line);
        } else if code(path) && !["//", "#", "*"].iter().any(|p| line.trim_start().starts_with(*p)) {
            let line = quoted().replace_all(line, |m: &Captures<'_>| {
                if legal_text().is_match(&m[0]) { saved.stash(&m[0], "legal literal") } else { m[0].to_owned() }
            });
            lines.push_str(&line);
        } else {
            lines.push_str(&saved.stash(line, "legal line"));
        }
    };
    for end in re!(r"\r\n|[\n\r\u{b}\u{c}\u{1c}-\u{1e}\u{85}\u{2028}\u{2029}]").find_iter(&text) {
        legal_line(&text[start..end.end()]);
        start = end.end();
    }
    if start != text.len() {
        legal_line(&text[start..]);
    }
    text = saved.replace(re!(r#"(?:https?|ssh|git)://[^\s<>"')]+|git@[^\s<>"')]+"#), &lines, "upstream/external URL");
    text = re!(r"uses: ([^\s#]+)").replace_all(&text, |m: &Captures<'_>| {
        let action = &m[1];
        if action.starts_with("./") || action.starts_with('$') {
            m[0].to_owned()
        } else {
            format!("uses: {}", saved.stash(action, "external workflow action"))
        }
    }).into_owned();
    if matches!(suffix(path), ".kt" | ".java") {
        text = saved.replace(re!(r#""k9mail""#), &text, "HTML compatibility prefix");
    }

    let mut identities = String::with_capacity(text.len());
    let mut start = 0;
    for m in re!(r"[A-Za-z0-9_.%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}").find_iter(&text) {
        if m.start() > 0 {
            let p = text.as_bytes()[m.start() - 1];
            if p.is_ascii_alphanumeric() || b"_.%+-".contains(&p) {
                continue;
            }
        }
        identities.push_str(&text[start..m.start()]);
        identities.push_str(&saved.stash(m.as_str(), "mail address or fixture identity"));
        start = m.end();
    }
    identities.push_str(&text[start..]);
    text = re!(r#"(?s)<string-array\b[^>]*\bname="client_id_preset_[^"]*"[^>]*>.*?</string-array>"#)
        .replace_all(&identities, |m: &Captures<'_>| {
            let value = re!(r"@(?:string|array|plurals)/[A-Za-z0-9_]+")
                .replace_all(&m[0], |r: &Captures<'_>| rewrite_plain(&r[0]));
            saved.stash(&value, "protocol identity preference array")
        }).into_owned();

    text = re!(r#"(?sm)buildConfigField\s*\([^)]*["']OAUTH_REDIRECT_SCHEME["'][^)]*\)|^[^\n]*oauthRedirectScheme[^\n]*"#)
        .replace_all(&text, |m: &Captures<'_>| saved.replace(quoted(), &m[0], "registered Gradle OAuth callback")).into_owned();
    text = saved.replace(re!(r#"android:scheme\s*=\s*["'](?:net\.thunderbird|app\.k9mail|com\.fsck\.k9)[^"']*["']"#),
        &text, "registered manifest OAuth callback");
    text = re!(r"(?s)@(?:field:|get:)?(?:[\w.]+\.)?(?:SerialName|Json|JsonProperty|JsonAlias)\s*\([^)]*\)")
        .replace_all(&text, |m: &Captures<'_>| saved.replace(quoted(), &m[0], "serialization annotation literal")).into_owned();
    text = re!(r#""(?:\\.|[^"\\])*"\s*:"#).replace_all(&text, |m: &Captures<'_>| {
        if re!(r"(?i)thunderbird|k9").is_match(&m[0]) {
            saved.stash(&m[0], "serialized JSON field name")
        } else { m[0].to_owned() }
    }).into_owned();
    text = saved.replace(re!(r#"(?:msauth|net\.thunderbird[^:\s\\"']*|app\.k9mail[^:\s\\"']*):/+[^\s\\"'<>]+"#),
        &text, "registered OAuth callback URI");
    text = saved.replace(re!(r"net\.thunderbird\.components[A-Za-z0-9_.$:/-]*"), &text, "external dependency identity");
    if !symbols.is_empty() {
        let pattern = Regex::new(&format!(r"\b(?:{})\b", symbols.join("|"))).expect("escaped external symbols");
        text = saved.replace(&pattern, &text, "external imported symbol");
    }
    if profile_path(path) {
        text = saved.replace(re!(r#"(?s)""".*?""""#), &text, "registered profile or schema fixture");
        // A source comment apostrophe must not swallow subsequent code.
        let literals = if code(path) {
            re!(r#""(?:\\.|[^"\\])*"|'(?:\\.|[^'\\\r\n])*'"#)
        } else {
            quoted()
        };
        text = saved.replace(literals, &text, "OAuth/profile/schema literal");
    } else if basename(path) != "AndroidManifest.xml" && !matches!(suffix(path), ".kts" | ".gradle")
        && re!(r"(?i)(?:^|/)(?:preferences?|storage|mailstore|migrations?|serializers?|serialization|schemas?|upgraders?)/").is_match(path)
    {
        text = quoted().replace_all(&text, |m: &Captures<'_>| {
            if re!(r"(?i)k9|thunderbird").is_match(&m[0]) {
                saved.stash(&m[0], "persisted compatibility literal")
            } else { m[0].to_owned() }
        }).into_owned();
    }
    for &token in WIRE_TOKENS {
        text = text.replace(token, &saved.stash(token, "import/export wire token"));
    }
    let text = rewrite_plain(&text).replace(r#"rootProject.name = "tfa""#, r#"rootProject.name = "email""#);
    saved.restore(text)
}

fn git(root: &Path, args: &[&str]) -> Result<Vec<u8>> {
    let output = Command::new("git").args(args).current_dir(root).output()?;
    if !output.status.success() {
        return Err(format!("git {} failed: {}", args.join(" "), String::from_utf8_lossy(&output.stderr).trim_end()).into());
    }
    Ok(output.stdout)
}

struct Change {
    source: String,
    target: String,
    before: Vec<u8>,
    after: Vec<u8>,
}

fn digest(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

fn metadata_if_present(path: &Path) -> Result<Option<fs::Metadata>> {
    match fs::symlink_metadata(path) {
        Ok(metadata) => Ok(Some(metadata)),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error.into()),
    }
}

// Walk top-down; inspecting children of untrusted parent symlinks would
// resolve paths outside the checkout. Missing suffix directories are allowed.
fn invalid_parent(root: &Path, path: &Path) -> Result<Option<PathBuf>> {
    let mut parents: Vec<_> = path.ancestors().skip(1).take_while(|p| *p != root).collect();
    while let Some(parent) = parents.pop() {
        match metadata_if_present(parent)? {
            Some(metadata) if !metadata.is_dir() => return Ok(Some(parent.to_owned())),
            Some(_) => {}
            None => break,
        }
    }
    Ok(None)
}

fn make_plan(root: &Path) -> Result<(Value, Vec<Change>)> {
    let raw = git(root, &["ls-files", "-z", "--cached", "--others", "--exclude-standard"])?;
    let mut paths = BTreeSet::new();
    for bytes in raw.split(|&c| c == 0).filter(|bytes| !bytes.is_empty()) {
        paths.insert(std::str::from_utf8(bytes).map_err(|_| "Rename requires UTF-8 repository paths; no files changed")?);
    }
    let mut contents = BTreeMap::new();
    let mut skipped = Vec::new();
    for path in paths {
        let absolute = root.join(path);
        if invalid_parent(root, &absolute)?.is_some() {
            skipped.push(json!({"path": path, "reason": "symlink/non-file"}));
            continue;
        }
        let Some(metadata) = metadata_if_present(&absolute)? else {
            continue;
        };
        if !metadata.is_file() {
            skipped.push(json!({"path": path, "reason": "symlink/non-file"}));
            continue;
        }
        let data = fs::read(&absolute)?;
        if is_protected(path) {
            skipped.push(json!({"path": path, "reason": "legal/provenance/external/self"}));
        } else if is_text_source(path) && std::str::from_utf8(&data).is_err() {
            skipped.push(json!({"path": path, "reason": "non-UTF8"}));
        }
        contents.insert(path, data);
    }
    let symbols = external_symbols(contents.iter().filter_map(|(path, data)| {
        if is_protected(path) || !is_text_source(path) { None } else { std::str::from_utf8(data).ok() }
    }));
    let mut destinations = BTreeMap::new();
    let mut changes = Vec::new();
    let mut entries = Vec::new();
    let mut exceptions = Vec::new();
    let mut collisions = Vec::new();
    for (&path, before) in &contents {
        let after = if is_protected(path) || !is_text_source(path) {
            None
        } else {
            std::str::from_utf8(before).ok().map(|input| {
                let (output, preserved) = rewrite_text(path, input, &symbols);
                if !preserved.is_empty() {
                    exceptions.push(json!({"path": path, "preserved": preserved}));
                }
                output.into_bytes()
            })
        };
        let target = destination(path);
        if let Some(previous) = destinations.insert(target.clone(), path) {
            collisions.push(json!({"destination": target, "sources": [previous, path]}));
        }
        if target != path {
            let absolute = root.join(&target);
            if invalid_parent(root, &absolute)?.is_some() {
                collisions.push(json!({"destination": target, "reason": "symlink/non-directory parent"}));
            } else if metadata_if_present(&absolute)?.is_some() && !contents.contains_key(target.as_str()) {
                collisions.push(json!({"destination": target, "reason": "untracked/ignored existing path"}));
            }
        }
        let changed = after.as_ref().is_some_and(|after| after != before);
        if target != path || changed {
            let after = after.unwrap_or_else(|| before.clone());
            entries.push(json!({
                "from": path, "to": target, "content_changed": changed,
                "before_sha256": digest(before), "after_sha256": digest(&after),
            }));
            changes.push(Change { source: path.to_owned(), target, before: before.clone(), after });
        }
    }
    let mapping: serde_json::Map<String, Value> = PACKAGE_MAP.iter().chain(MODULE_MAP)
        .map(|&(from, to)| (from.to_owned(), json!(to))).collect();
    let report = json!({
        "mode": "dry-run",
        "root": root,
        "mapping": mapping,
        "symbol_rules": {
            "Thunderbird": "Email", "THUNDERBIRD": "EMAIL",
            "K9Mail": "LegacyMail", "K9 class prefix": "LegacyMail",
            "thunderbird internal identifier": "email",
        },
        "external_symbols_preserved": symbols,
        "changes": entries,
        "exceptions": exceptions,
        "protected_files": skipped,
        "collisions": collisions,
        "limitations": [
            "No OAuth registrations or external Maven artifacts are invented.",
            "Upstream URLs, legal notices, components source and third_party provenance remain.",
            "Persisted legacy settings/export literals intentionally retain compatibility.",
            "Stop concurrent editors and builds before applying; review all exceptions.",
            "Run a complete build and migration/import checks after applying.",
        ],
    });
    Ok((report, changes))
}

fn verify_source(root: &Path, change: &Change) -> Result<()> {
    let source = root.join(&change.source);
    if invalid_parent(root, &source)?.is_some()
        || !metadata_if_present(&source)?.is_some_and(|meta| meta.is_file())
        || fs::read(&source)? != change.before
    {
        return Err(format!("Concurrent edit detected: {}", change.source).into());
    }
    Ok(())
}

fn verify_target(root: &Path, change: &Change) -> Result<()> {
    let target = root.join(&change.target);
    if let Some(parent) = invalid_parent(root, &target)? {
        return Err(format!("Unexpected destination parent: {}", parent.display()).into());
    }
    if metadata_if_present(&target)?.is_some() {
        return Err(format!("Unexpected destination path: {}", target.display()).into());
    }
    Ok(())
}

fn apply_changes(root: &Path, changes: &[Change]) -> Result<String> {
    for change in changes {
        verify_source(root, change)?;
    }
    let git_dir = String::from_utf8(git(root, &["rev-parse", "--absolute-git-dir"])?)?;
    let backup = Path::new(git_dir.trim()).join("fork-rename-backup.tar.gz");
    if backup.exists() && !changes.is_empty() {
        return Err(format!("Existing backup: preserve it before a second apply: {}", backup.display()).into());
    }
    if changes.is_empty() {
        return Ok("no changes".to_owned());
    }
    let file = fs::OpenOptions::new().write(true).create_new(true).open(&backup)?;
    let encoder = flate2::write::GzEncoder::new(file, flate2::Compression::default());
    let mut archive = tar::Builder::new(encoder);
    archive.follow_symlinks(false);
    for change in changes {
        verify_source(root, change)?;
        archive.append_path_with_name(root.join(&change.source), &change.source)?;
    }
    archive.into_inner()?.finish()?.sync_all()?;

    let sources: BTreeSet<&str> = changes.iter().map(|change| change.source.as_str()).collect();
    for change in changes {
        if change.source == change.target {
            continue;
        }
        if sources.contains(change.target.as_str()) {
            return Err(format!("Rename chain needs manual review: {} -> {}", change.source, change.target).into());
        }
        verify_target(root, change)?;
    }
    let mut parents = BTreeSet::new();
    for change in changes {
        verify_source(root, change)?;
        if change.source != change.target {
            verify_target(root, change)?;
        }
        let source = root.join(&change.source);
        let target = root.join(&change.target);
        fs::create_dir_all(target.parent().expect("Git path has a parent"))?;
        if change.source != change.target {
            fs::rename(&source, &target)?;
            parents.extend(source.ancestors().skip(1).take_while(|p| *p != root).map(Path::to_owned));
        }
        if change.before != change.after {
            fs::write(target, &change.after)?;
        }
    }
    let mut parents: Vec<_> = parents.into_iter().collect();
    parents.sort_by_key(|p| std::cmp::Reverse(p.components().count()));
    for parent in parents {
        let _ = fs::remove_dir(parent); // Never remove a nonempty directory.
    }
    Ok(backup.to_string_lossy().into_owned())
}

fn pretty(value: &Value) -> Result<String> {
    use std::fmt::Write as _;
    let json = serde_json::to_string_pretty(value)?;
    let mut ascii = String::with_capacity(json.len());
    for ch in json.chars() {
        if ch < '\u{7f}' {
            ascii.push(ch);
        } else {
            for &mut unit in ch.encode_utf16(&mut [0; 2]) {
                write!(ascii, "\\u{unit:04x}").expect("String writes cannot fail");
            }
        }
    }
    Ok(ascii)
}

const USAGE: &str = "usage: rename-fork [-h] [--apply | --dry-run] [--report REPORT]";

fn usage_error(message: impl std::fmt::Display) -> crate::Exit {
    Exit { code: 2, message: format!("{USAGE}\nrename-fork: error: {message}") }
}

pub fn run(args: &[String]) -> Result<()> {
    let (mut apply, mut dry_run, mut report_path) = (false, false, None);
    let mut iter = args.iter();
    while let Some(arg) = iter.next() {
        let (flag, inline) = arg.split_once('=').map_or((arg.as_str(), None), |(flag, value)| (flag, Some(value)));
        let candidates: Vec<_> = ["--apply", "--dry-run", "--report", "--help"]
            .into_iter().filter(|option| flag.starts_with("--") && option.starts_with(flag)).collect();
        let flag = if let [only] = candidates.as_slice() { *only } else { flag };
        match (flag, inline) {
            ("--help" | "-h", None) => {
                println!("{USAGE}\n\nPlan/apply the fork rename after every other editor has stopped.\n\noptions:\n  -h, --help       show this help message and exit\n  --apply          Apply only after review and stopping other editors\n  --dry-run        Default; calculate the complete plan without edits\n  --report REPORT  Write JSON report (prefer a path outside the working tree)");
                return Ok(());
            }
            ("--apply", None) if !dry_run => apply = true,
            ("--dry-run", None) if !apply => dry_run = true,
            ("--apply" | "--dry-run", None) => return Err(usage_error("--apply and --dry-run are mutually exclusive").into()),
            ("--report", value) => {
                let path = value.or_else(|| iter.next().map(String::as_str).filter(|s| !s.starts_with('-') || *s == "-"))
                    .ok_or_else(|| usage_error("argument --report: expected one argument"))?;
                report_path = Some(PathBuf::from(path));
            }
            ("--", None) if iter.len() == 0 => {}
            _ => return Err(usage_error(format!("unrecognized argument: {arg}")).into()),
        }
    }
    let root = repo_root().canonicalize()?;
    let (mut report, changes) = make_plan(&root)?;
    if !report["collisions"].as_array().expect("collisions array").is_empty() {
        if let Some(path) = &report_path {
            fs::write(path, format!("{}\n", pretty(&report)?))?;
        }
        println!("{}", pretty(&json!({"collisions": report["collisions"]}))?);
        return Err(Exit { code: 2, message: String::new() }.into());
    }
    if apply {
        report["backup"] = json!(apply_changes(&root, &changes)?);
        report["mode"] = json!("applied");
    }
    if let Some(path) = &report_path {
        fs::write(path, format!("{}\n", pretty(&report)?))?;
    }
    println!("{}", pretty(&json!({
        "mode": report["mode"], "changed_files": changes.len(),
        "moved_files": changes.iter().filter(|change| change.source != change.target).count(),
        "preserved_exception_files": report["exceptions"].as_array().expect("exceptions array").len(),
        "collisions": report["collisions"], "report": report_path,
    }))?);
    Ok(())
}

#[cfg(test)]
#[path = "rename_tests.rs"]
mod tests;
