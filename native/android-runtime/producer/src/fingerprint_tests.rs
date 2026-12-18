// SPDX-License-Identifier: Apache-2.0
use super::*;
use std::process::Command;

const ABIS: [&str; 4] = ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"];
const PRODUCER_FILE: &str = "native/android-runtime/producer/src/generate.rs";

struct Cohort {
    _temporary: tempfile::TempDir,
    root: PathBuf,
    sdk: PathBuf,
    engine: PathBuf,
    distribution: PathBuf,
    host: PathBuf,
}

fn put(path: &Path, bytes: &[u8]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, bytes).unwrap();
}

fn put_json(path: &Path, value: &Value) {
    put(path, &serde_json::to_vec_pretty(value).unwrap());
}

fn git(dir: &Path, args: &[&str]) -> String {
    let output = Command::new("git")
        .arg("-C")
        .arg(dir)
        .args([
            "-c", "user.name=Mail Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null",
        ])
        .args(args)
        .output()
        .unwrap();
    assert!(output.status.success(), "Git {args:?}: {}", String::from_utf8_lossy(&output.stderr));
    String::from_utf8(output.stdout).unwrap().trim().to_owned()
}

fn pinned_checkout(path: &Path, project: &str, files: &[(&str, &[u8])]) -> Value {
    for (name, bytes) in files {
        put(&path.join(name), bytes);
    }
    git(path, &["init", "-q", "--object-format=sha1"]);
    git(path, &["add", "--force", "."]);
    git(path, &["commit", "-qm", "fingerprint fixture"]);
    json!({
        "repository": format!("https://github.com/SmallThingz/{project}.git"),
        "commit": git(path, &["rev-parse", "HEAD"]),
    })
}

fn copy_registered(source: &Path, runtime: &Path, root: &Path, inputs: &mut Map<String, Value>) {
    if source.is_dir() {
        for child in fs::read_dir(source).unwrap() {
            copy_registered(&child.unwrap().path(), runtime, root, inputs);
        }
    } else {
        let path = format!("{RUNTIME}/{}", source.strip_prefix(runtime).unwrap().display());
        let copy = root.join(&path);
        put(&copy, &fs::read(source).unwrap());
        inputs.insert(path, json!(packaged::digest(&copy).unwrap()));
    }
}

impl Cohort {
    fn new() -> Self {
        let temporary = tempfile::tempdir().unwrap();
        let root = temporary.path().join("mail");
        let sdk = temporary.path().join("sdk");
        let engine = temporary.path().join("engine");
        let distribution = temporary.path().join("distribution");
        let host = temporary.path().join("host").join(packaged::LIBRARY);
        let sdk_pin = pinned_checkout(&sdk, "native-ui-components", &[
            ("example.kt", b"// Binding fixture\n"),
            ("LICENSE", b"Example fixture license\n"),
        ]);
        let engine_pin = pinned_checkout(&engine, "native-ui", &[("NOTICE", b"Engine fixture notice\n")]);
        let runtime = root.join(RUNTIME);
        put_json(&runtime.join("source.json"), &sdk_pin);
        put_json(&runtime.join("engine.json"), &engine_pin);
        put_json(&runtime.join("components.json"), &json!({"example": {}}));
        put(&runtime.join("Cargo.lock"), b"version = 4\n");
        let mut inputs = Map::new();
        for entry in ["source.json", "engine.json", "components.json", "Cargo.lock"] {
            inputs.insert(format!("{RUNTIME}/{entry}"), json!(packaged::digest(&runtime.join(entry)).unwrap()));
        }
        // The verifier authenticates the actual executable's producer source as well
        // as the working copy, so bind both to the same genuine file bytes.
        let actual_runtime = runtime_dir();
        for entry in ["Cargo.toml", "Cargo.lock", "src"] {
            copy_registered(&actual_runtime.join("producer").join(entry), &actual_runtime, &root, &mut inputs);
        }
        for file in packaged::READER_PAINT {
            let path = format!("native/mail-renderer/src/{file}");
            let source = actual_runtime.join("../mail-renderer/src").join(file);
            put(&root.join(&path), &fs::read(&source).unwrap());
            inputs.insert(path, json!(packaged::digest(&source).unwrap()));
        }
        let keep = "-keep class Fixture { native <methods>; }";
        put(&root.join("app/proguard-rules.pro"), format!("{keep}\n").as_bytes());
        let existing = "app/src/main/assets/legal/LICENSE";
        put(&root.join(existing), &fs::read(sdk.join("LICENSE")).unwrap());

        let mut android = Map::new();
        for abi in ABIS {
            let path = distribution.join(abi).join(packaged::LIBRARY);
            put(&path, format!("Android fixture {abi}\n").as_bytes());
            android.insert(abi.to_owned(), json!(packaged::digest(&path).unwrap()));
        }
        put(&host, b"Linux fixture\n");
        put_json(&runtime.join("artifacts.json"), &json!({
            "android": android,
            "bindings": {
                "kotlin/example.kt": {
                    "source": "example.kt", "sha256": packaged::digest(&sdk.join("example.kt")).unwrap(),
                },
            },
            "components": ["example"],
            "inputs": inputs,
            "keep": [keep],
            "legal": {
                "LICENSE": {
                    "existing": existing, "sha256": packaged::digest(&sdk.join("LICENSE")).unwrap(),
                },
                "NOTICE": {
                    "asset": "legal/NOTICE", "repository": "native-ui",
                    "sha256": packaged::digest(&engine.join("NOTICE")).unwrap(),
                },
            },
            "linuxX86_64": packaged::digest(&host).unwrap(),
        }));
        Self { _temporary: temporary, root, sdk, engine, distribution, host }
    }

    fn options(&self) -> Options {
        Options {
            sdk: Some(self.sdk.clone()),
            engine: Some(self.engine.clone()),
            distribution: Some(self.distribution.clone()),
            host: Some(self.host.clone()),
            ..Options::default()
        }
    }

    fn modify_release(&self, modify: impl FnOnce(&mut Value)) {
        let path = self.root.join(RUNTIME).join("artifacts.json");
        let mut release = read_json(&path).unwrap();
        modify(&mut release);
        put_json(&path, &release);
    }

    fn check(&self, opts: &Options) -> Value {
        snapshot(&self.root, opts).unwrap()
    }

    fn rejections(&self, opts: &Options, expected: &str) {
        let error = snapshot(&self.root, opts).unwrap_err().to_string();
        assert!(error.contains(expected), "Expected {expected:?}, received {error:?}");
    }
}

#[test]
fn binary_pin_changes_the_production_digest() {
    let cohort = Cohort::new();
    let mut opts = cohort.options();
    opts.distribution = None; // Compare admitted metadata without staging the alternative distribution.
    let first = cohort.check(&opts);
    let previous_abi = cohort.distribution.join("x86").join(packaged::LIBRARY);
    put(&previous_abi, b"Replacement x86 fixture binary\n");
    cohort.modify_release(|release| {
        release["android"]["x86"] = json!(packaged::digest(&previous_abi).unwrap());
    });
    let second = cohort.check(&opts);
    assert_ne!(first["production_sha256"], second["production_sha256"]);
    assert_ne!(first["groups"]["native_ui"], second["groups"]["native_ui"]);
    assert_ne!(first["native_ui"]["android_sha256"], second["native_ui"]["android_sha256"]);
}

#[test]
fn changed_engine_pin_and_producer_input_fail_verification() {
    let cohort = Cohort::new();
    let opts = cohort.options();
    cohort.check(&opts);
    for relative in [format!("{RUNTIME}/engine.json"), PRODUCER_FILE.to_owned()] {
        let path = cohort.root.join(relative);
        let original = fs::read(&path).unwrap();
        let mut changed = original.clone();
        changed.push(b'\n');
        put(&path, &changed);
        cohort.rejections(&opts, "changed registered native input");
        put(&path, &original);
    }
}

#[test]
fn incomplete_abi_set_and_changed_distribution_are_rejected() {
    let cohort = Cohort::new();
    let opts = cohort.options();
    let verified = cohort.check(&opts);
    assert_eq!(verified["native_ui"]["verified_android_libraries"], json!(4));
    assert_eq!(verified["native_ui"]["verified_host_library"], json!(true));
    assert_eq!(
        verified["native_ui"]["verified_checkouts"],
        json!(["native-ui", "native-ui-components"]),
    );
    let bad_binary = cohort.distribution.join("x86_64").join(packaged::LIBRARY);
    put(&bad_binary, b"Unexpected distribution bytes");
    cohort.rejections(&opts, "changed registered native input");
    cohort.modify_release(|release| {
        release["android"].as_object_mut().unwrap().remove("x86");
    });
    cohort.rejections(&opts, "Incomplete registered Android ABI set");
}

#[test]
fn producer_completeness_requires_a_registered_manifest_lock_and_every_source() {
    for file in [
        "native/android-runtime/producer/Cargo.toml",
        "native/android-runtime/producer/Cargo.lock",
        PRODUCER_FILE,
        "native/mail-renderer/src/android_reader_contrast.rs",
        "native/mail-renderer/src/android_canvas.rs",
    ] {
        let cohort = Cohort::new();
        let opts = cohort.options();
        cohort.check(&opts);
        cohort.modify_release(|release| {
            assert!(release["inputs"].as_object_mut().unwrap().remove(file).is_some());
        });
        cohort.rejections(&opts, &format!("does not register producer input {file}"));
    }
}
