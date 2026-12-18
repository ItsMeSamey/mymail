//! Black-box contracts for a freshly built featureflags host binary.
use crate::{repo_root, Result};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

fn invoke(exe: &Path, mode: &str, source: &Path, schema: &Path, dest: &Path, good: bool) -> Result<()> {
    let output = Command::new(exe).arg(mode).args([source, schema, dest]).output()?;
    if output.status.success() != good {
        return Err(format!(
            "{mode} {} with schema {} returned {}, expected {}: {}",
            source.display(), schema.display(), output.status,
            if good { "success" } else { "failure" },
            String::from_utf8_lossy(&output.stderr),
        ).into());
    }
    Ok(())
}

fn require(ok: bool, message: &str) -> Result<()> {
    if ok { Ok(()) } else { Err(message.to_owned().into()) }
}

fn files(path: &Path, found: &mut Vec<PathBuf>) -> Result<()> {
    for entry in fs::read_dir(path)? {
        let entry = entry?;
        let path = entry.path();
        if path.is_file() {
            found.push(path);
        } else if entry.file_type()?.is_dir() {
            files(&path, found)?;
        }
    }
    Ok(())
}

fn normalize_crlf(data: &[u8]) -> Vec<u8> {
    data.iter().enumerate().filter_map(|(i, &byte)| {
        (byte != b'\r' || data.get(i + 1) != Some(&b'\n')).then_some(byte)
    }).collect()
}

pub fn run(args: &[String]) -> Result<()> {
    let [exe] = args else { return Err("usage: mail-tools check-featureflags FEATUREFLAGS_BIN".into()) };
    let exe = fs::canonicalize(exe)?;
    let config = repo_root().join("config/featureflag");
    let catalog = config.join("email_mobile_featureflag.catalog.json");
    let schema = config.join("email_mobile_featureflag.schema.json");
    let keys = "kotlin/app/smallthings/email/core/featureflag/keys/GeneratedFeatureFlagKey.kt";
    let baseline = "kotlin/app/smallthings/email/core/featureflag/keys/GeneratedFeatureFlagBaseline.kt";
    let raw = "res/raw/email_mobile_featureflag_catalog.json";
    let temp = tempfile::tempdir()?;
    let temp = temp.path();
    let (legacy, neutral, bad) = (temp.join("legacy"), temp.join("neutral"), temp.join("bad"));
    let invoke = |mode, src: &Path, spec: &Path, dest: &Path, good| {
        invoke(&exe, mode, src, spec, dest, good)
    };
    let android = temp.join("android");
    const ANDROID: &str = "--android-baseline";
    const LEGACY: &str = "--legacy-android";
    const CATALOG: &str = "--catalog-only";
    invoke(LEGACY, &catalog, &schema, &legacy, true)?;
    invoke(ANDROID, &catalog, &schema, &android, true)?;
    let mut android_files = Vec::new();
    files(&android, &mut android_files)?;
    android_files.sort();
    require(
        android_files == [android.join(baseline), android.join(keys)],
        "Android baseline should emit only the baseline data and existing key binding",
    )?;
    require(fs::read(android.join(keys))? == fs::read(legacy.join(keys))?, "Android keys differ from compatibility output")?;
    invoke(ANDROID, &catalog, &schema, &legacy, false)?;
    invoke(LEGACY, &catalog, &schema, &android, false)?;
    let catalog_data = fs::read(&catalog)?;
    require(fs::read(legacy.join(raw))? == catalog_data, "legacy catalog bytes differ")?;
    // Original JavaExec output for this exact catalog.
    if format!("{:x}", Sha256::digest(normalize_crlf(&catalog_data)))
        == "bcb90848a95e9fdf6a08f6bf38cd96ff40197b3fa0f0db6b1e1a37ce66fb2da4"
    {
        require(
            format!("{:x}", Sha256::digest(fs::read(legacy.join(keys))?))
                == "f1cba8cc0de02f36cbbc35bf769fc22fa2fa7a32ed33e05249de7126621cb10a",
            "legacy generated keys differ from the original JavaExec output",
        )?;
    }
    invoke(CATALOG, &catalog, &schema, &legacy, false)?;
    invoke(CATALOG, &catalog, &schema, &neutral, true)?;
    let mut neutral_files = Vec::new();
    files(&neutral, &mut neutral_files)?;
    require(neutral_files == [neutral.join(raw)], "catalog-only generated unexpected files")?;
    let fixture = temp.join("catalog");
    let mut base = json!({"version":"x", "flags":[{"key":"ab", "default":false}], "overrides":{}});
    let flag = base["flags"][0].clone();
    for (member, trials) in [
        ("version", vec![Value::Null, json!(""), json!(3)]),
        ("flags", vec![
            Value::Null, json!([]), json!([flag, flag]),
            json!([flag, {"key":"ab","default":true}]),
            json!([{"key":"x","default":true}]),
            json!([{"key":"ab","default":"true"}]),
            json!([{"key":"ab","default":false,"time_to_promote":"2100-02-29"}]),
            json!([{"key":"ab","default":false,"type":"text"}]),
            json!([{"key":"ab","default":true,"extra":{}}]),
        ]),
        ("overrides", vec![
            json!({"noapp":{}}), json!({"k9":{"beta":{}}}),
            json!({"k9":{"debug":{"ab":false}}}),
            json!({"k9":{"release":{"never_defined":false}}}),
        ]),
    ] {
        for trial in trials {
            let good = (member == "version" && trial == json!(""))
                || (member == "flags" && trial == json!([]));
            let mut object = base.clone();
            if trial.is_null() {
                object.as_object_mut().expect("catalog object").remove(member);
            } else {
                object[member] = trial;
            }
            fs::write(&fixture, serde_json::to_vec(&object)?)?;
            invoke(CATALOG, &fixture, &schema, if good { &neutral } else { &bad }, good)?;
        }
    }
    base["flags"][0]["description"] = json!("quote\" slash\\ dollar$ newline\n x\u{80} 💌");
    base["flags"][0]["time_to_promote"] = json!("2000-02-29");
    base["overrides"] = json!({"k9":{"release":{"ab":true}}});
    fs::write(&fixture, serde_json::to_vec(&base)?)?;
    invoke(LEGACY, &fixture, &schema, &legacy, true)?;
    require(
        fs::read_to_string(legacy.join(keys))?.contains(r#"quote\" slash\\ dollar\$ newline\n x\u0080 💌"#),
        "generated Kotlin description was escaped incorrectly",
    )?;
    base["flags"].as_array_mut().expect("catalog flags").insert(0, json!({"key":"zz", "default":true}));
    fs::write(&fixture, serde_json::to_vec(&base)?)?;
    invoke(LEGACY, &fixture, &schema, &legacy, true)?;
    let code = fs::read_to_string(legacy.join(keys))?;
    require(
        matches!((code.find(r#"ZZ("zz", null)"#), code.find(r#"AB("ab","#)), (Some(zz), Some(ab)) if zz < ab),
        "generated Kotlin key order differs from catalog",
    )?;
    // Source-order is zz, ab. Daily explicitly disables zz and enables ab;
    // release uses the defaults even when the ignored K-9 release row differs.
    base["overrides"]["thunderbird"] = json!({
        "daily": {"zz": false, "ab": true},
        "debug": {"ab": true},
        "release": {},
    });
    fs::write(&fixture, serde_json::to_vec(&base)?)?;
    invoke(ANDROID, &fixture, &schema, &android, true)?;
    let code = fs::read_to_string(android.join(baseline))?;
    require(
        code.contains(r#"DEFAULT_ROW = "10""#)
            && code.contains(r#"app != "email" -> DEFAULT_ROW"#)
            && code.contains(r#"buildType == "daily" -> "01""#)
            && code.contains(r#"buildType == "debug" -> "11""#)
            && !code.contains(r#""release""#),
        "baseline variant order, historical mapping, explicit false or fallback changed",
    )?;
    base["overrides"].as_object_mut().expect("catalog overrides").remove("k9");
    fs::write(&fixture, serde_json::to_vec(&base)?)?;
    invoke(ANDROID, &fixture, &schema, &bad, false)?;
    base["flags"] = json!([]);
    base["overrides"] = json!({"thunderbird": {}, "k9": {}});
    fs::write(&fixture, serde_json::to_vec(&base)?)?;
    invoke(ANDROID, &fixture, &schema, &android, true)?;
    let code = fs::read_to_string(android.join(baseline))?;
    require(code.contains(r#"DEFAULT_ROW = """#), "empty catalog produces a nonempty baseline")?;
    fs::write(&fixture, fs::read_to_string(&schema)?.replace("\"version\"", "\"epoch\""))?;
    invoke(CATALOG, &catalog, &fixture, &bad, false)?;
    let short = r#"{"version":"x","flags":[{"key":"ab","default":true}],"overrides":{}}"#;
    for malformed in [
        format!("{short}x"),
        short.replace(r#""version":"x""#, r#""version":"x","version":"y""#),
        short.replace(r#""default":true"#, r#""default":true,"description":"\ud800""#),
        short.replace("true}", "true,}"),
    ] {
        fs::write(&fixture, malformed)?;
        invoke(CATALOG, &fixture, &schema, &bad, false)?;
    }
    require(!bad.exists(), "invalid input produced files")?;
    Ok(())
}
