//! Incremental Android source generation on synthetic local SDK inputs.

use super::*;
use crate::packaged::digest;
use serde_json::json;
use std::os::unix::fs::symlink;
use tempfile::TempDir;

struct Fixture {
    _temporary: TempDir,
    ui: PathBuf,
    mail: PathBuf,
    out: PathBuf,
}

impl Fixture {
    fn new() -> Self {
        let temporary = tempfile::tempdir().unwrap();
        let ui = temporary.path().join("sdk");
        let mail = temporary.path().join("mail");
        let out = temporary.path().join("generated");
        fs::create_dir(&ui).unwrap();
        let git = |args: &[&str]| {
            let output = Command::new("git").arg("-C").arg(&ui).args(args).output().unwrap();
            assert!(output.status.success(), "git {args:?}: {}", String::from_utf8_lossy(&output.stderr));
        };
        git(&["init", "-q"]);

        // Exercise the actual index lookup and XML validation, not a resource stub.
        const LABELS: &[&str] = &[
            "in_progress", "native_theme_title", "native_theme_system", "native_theme_light",
            "native_theme_dark", "native_dropdown_previous_option",
        ];
        for (relative, keys) in [
            ("translations/en/strings.xml", LABELS),
            ("app/mail/translations/en/strings.xml", &["mail"][..]),
        ] {
            let path = ui.join(relative);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            let mut xml = String::from("<resources>");
            for key in keys {
                use std::fmt::Write as _;
                write!(xml, "<string name=\"{key}\">{key}</string>").unwrap();
            }
            xml.push_str("</resources>");
            fs::write(path, xml).unwrap();
        }
        git(&["add", "translations", "app/mail/translations"]);
        Self { _temporary: temporary, ui, mail, out }
    }

    fn source(&self, name: &str, text: &str) -> Value {
        let path = self.ui.join(name);
        fs::write(&path, text).unwrap();
        json!({"source": name, "sha256": digest(&path).unwrap()})
    }

    fn generate(&self, bindings: &Value, legal: &Value) -> Result<()> {
        generate_bindings(&self.ui, &self.ui, &self.mail, &self.out, &json!({
            "bindings": bindings,
            "legal": legal,
        }))
    }

    fn actual_sources(&self) -> BTreeMap<String, String> {
        fn collect(root: &Path, directory: &Path, files: &mut BTreeMap<String, String>) {
            for entry in fs::read_dir(directory).unwrap() {
                let path = entry.unwrap().path();
                if path.is_dir() {
                    collect(root, &path, files);
                } else if path.is_file() {
                    files.insert(
                        path.strip_prefix(root).unwrap().to_str().unwrap().into(),
                        fs::read_to_string(path).unwrap(),
                    );
                }
            }
        }
        let mut files = BTreeMap::new();
        for lang in ["java", "kotlin"] {
            collect(&self.out, &self.out.join(lang), &mut files);
        }
        files
    }
}

#[test]
fn removed_renamed_and_relocated_bindings_do_not_survive_reuse() {
    let fixture = Fixture::new();
    let keep = fixture.source("Shared", "keep");
    let old = fixture.source("Old", "old");
    let new = fixture.source("New", "new");
    fixture.generate(&json!({
        "java/a/Keep.java": &keep, "kotlin/a/MailLaunch.kt": &old, "java/a/Obsolete.java": &old,
    }), &json!({})).unwrap();
    let sentinels = [
        fixture.out.join("assets/unrelated"),
        fixture.out.join("res/raw/unrelated"),
        fixture.mail.join("src/a/Original.kt"),
    ];
    for path in &sentinels {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, "unchanged").unwrap();
    }

    fixture.generate(&json!({
        "java/a/Keep.java": keep, "java/b/RenamedLaunch.java": new,
    }), &json!({})).unwrap();
    assert_eq!(fixture.actual_sources(), BTreeMap::from([
        ("java/a/Keep.java".into(), "keep".into()),
        ("java/b/RenamedLaunch.java".into(), "new".into()),
    ]));
    fixture.generate(&json!({}), &json!({})).unwrap();
    assert!(fixture.actual_sources().is_empty());
    assert!(["java", "kotlin"].iter().all(|lang| fixture.out.join(lang).is_dir()));
    for sentinel in sentinels {
        assert_eq!(fs::read_to_string(sentinel).unwrap(), "unchanged");
    }
}

#[test]
fn late_verification_error_preserves_both_previous_source_trees() {
    let fixture = Fixture::new();
    let old = fixture.source("Old", "previous");
    fixture.generate(&json!({"java/A.java": &old, "kotlin/B.kt": &old}), &json!({})).unwrap();
    let before = fixture.actual_sources();
    let new = fixture.source("New", "replacement");
    let bad_hash = "0".repeat(64);
    let bad = json!({"source": "Old", "sha256": &bad_hash});
    for (label, bindings, legal, diagnostic) in [
        (
            "changed Kotlin binding",
            json!({"java/A.java": &new, "kotlin/C.kt": bad}),
            json!({}),
            "Missing or changed registered native input",
        ),
        (
            "changed SDK notice",
            json!({"java/A.java": &new}),
            json!({"Old": {"sha256": bad_hash, "asset": "legal/license"}}),
            "Missing or changed registered native input",
        ),
        (
            "missing application license",
            json!({"java/A.java": &new}),
            json!({"Old": {"sha256": &old["sha256"], "existing": "missing-license"}}),
            "missing-license",
        ),
        (
            "binding destination traversal",
            json!({"java/A.java": &new, "java/../outside.kt": old}),
            json!({}),
            "Invalid binding destination",
        ),
    ] {
        let error = fixture.generate(&bindings, &legal).unwrap_err().to_string();
        assert!(error.contains(diagnostic), "{label}: {error}");
        assert_eq!(fixture.actual_sources(), before, "{label}");
    }
    assert!(!fixture.out.join("outside.kt").exists());
}

#[test]
fn does_not_follow_a_redirected_generated_source_root() {
    let fixture = Fixture::new();
    fixture.generate(&json!({}), &json!({})).unwrap();
    fs::create_dir(&fixture.mail).unwrap();
    let original = fixture.mail.join("Original.kt");
    fs::write(&original, "keep").unwrap();
    let kotlin = fixture.out.join("kotlin");
    fs::remove_dir(&kotlin).unwrap();
    symlink(&fixture.mail, &kotlin).unwrap();

    let error = fixture.generate(&json!({}), &json!({})).unwrap_err().to_string();
    assert!(error.contains("generated binding directory"), "{error}");
    assert!(fs::symlink_metadata(kotlin).unwrap().is_symlink());
    assert_eq!(fs::read_to_string(original).unwrap(), "keep");
}
