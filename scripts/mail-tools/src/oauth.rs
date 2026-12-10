use crate::Result;
use regex::Regex;
use std::{collections::BTreeMap, fs, path::Path, process::Command};

const ANDROID: &str = "http://schemas.android.com/apk/res/android";
pub(crate) const A: &str = "{http://schemas.android.com/apk/res/android}";
const RECEIVER: &str = "net.openid.appauth.RedirectUriReceiverActivity";
const REGISTERED_BASE: &str = "net.thunderbird.android";
const APP_BASE: &str = "app.smallthings.email";
const VARIANTS: [&str; 3] = ["release", "debug", "delivery"];

#[derive(Default)]
pub(crate) struct Element {
    pub tag: String,
    pub attrs: BTreeMap<String, String>,
    pub children: Vec<Element>,
}
impl Element {
    pub fn get(&self, name: &str) -> Option<&str> { self.attrs.get(name).map(String::as_str) }
    pub fn android(&self, name: &str) -> Option<&str> { self.get(&format!("{A}{name}")) }
    pub fn named<'a>(&'a self, tag: &'a str) -> impl Iterator<Item = &'a Element> {
        self.children.iter().filter(move |node| node.tag == tag)
    }
    fn descendants<'a>(&'a self, tag: &str, found: &mut Vec<&'a Element>) {
        if self.tag == tag { found.push(self); }
        for child in &self.children { child.descendants(tag, found); }
    }
}

fn xml_name(namespace: Option<&str>, local: &str) -> String {
    namespace.map_or_else(|| local.into(), |uri| format!("{{{uri}}}{local}"))
}
fn from_xml(node: roxmltree::Node<'_, '_>) -> Element {
    Element {
        tag: xml_name(node.tag_name().namespace(), node.tag_name().name()),
        attrs: node.attributes().map(|a| (xml_name(a.namespace(), a.name()), a.value().into())).collect(),
        children: node.children().filter(roxmltree::Node::is_element).map(from_xml).collect(),
    }
}

pub(crate) fn parse_aapt2_xmltree(text: &str) -> Result<Element> {
    let e = Regex::new(r"^(\s*)E: ([^\s(]+)")?;
    let a = Regex::new(r"^\s*A: ([^=]+)=(.*)$")?;
    let quoted = Regex::new(r#"^("(?:[^"\\]|\\.)*")"#)?;
    let boolean = Regex::new(r"^\(type 0x12\)0x([0-9a-fA-F]+)$")?;
    let expanded = format!("{ANDROID}:");
    let mut root = None;
    let mut stack: Vec<(usize, Element)> = Vec::new();
    let close = |stack: &mut Vec<(usize, Element)>, root: &mut Option<Element>| {
        let (_, node) = stack.pop().expect("open element");
        if let Some((_, parent)) = stack.last_mut() { parent.children.push(node); }
        else if root.is_none() { *root = Some(node); }
    };
    for line in text.lines() {
        if let Some(c) = e.captures(line) {
            let indent = c[1].chars().count();
            while stack.last().is_some_and(|(prior, _)| *prior >= indent) { close(&mut stack, &mut root); }
            stack.push((indent, Element { tag: c[2].into(), ..Element::default() }));
        } else if let (Some(c), Some((_, node))) = (a.captures(line), stack.last_mut()) {
            let name = c[1].split('(').next().expect("attribute name");
            let key = if let Some(local) = name.strip_prefix(&expanded).or_else(|| name.strip_prefix("android:")) {
                format!("{A}{local}")
            } else { name.into() };
            let value = c[2].trim();
            let value = if let Some(m) = quoted.captures(value) { serde_json::from_str(&m[1])? }
                else if let Some(m) = boolean.captures(value) {
                    (if m[1].bytes().any(|b| b != b'0') { "true" } else { "false" }).into()
                } else { value.split_whitespace().next().ok_or("Missing aapt2 attribute value")?.into() };
            node.attrs.insert(key, value);
        }
    }
    while !stack.is_empty() { close(&mut stack, &mut root); }
    root.filter(|node| node.tag == "manifest").ok_or_else(|| "aapt2 did not return an Android manifest".into())
}

pub(crate) fn apk_manifest(aapt2: &str, apk: &Path) -> Result<Element> {
    let output = Command::new(aapt2).args(["dump", "xmltree"]).arg(apk)
        .args(["--file", "AndroidManifest.xml"]).output()?;
    if !output.status.success() {
        return Err(format!("aapt2 manifest dump failed: {}", output.status).into());
    }
    parse_aapt2_xmltree(std::str::from_utf8(&output.stdout)?)
}

fn expected_identity(variant: &str) -> (String, String) {
    let suffix = if variant == "release" { "" } else { ".debug" };
    (format!("{APP_BASE}{suffix}"), format!("{REGISTERED_BASE}{suffix}"))
}

fn callback_errors(root: &Element, variant: &str) -> Vec<String> {
    let (package, scheme) = expected_identity(variant);
    let mut errors = Vec::new();
    if root.get("package") != Some(package.as_str()) { errors.push("APK package does not match selected variant".into()); }
    let mut receivers = Vec::new();
    root.descendants("activity", &mut receivers);
    receivers.retain(|node| node.android("name") == Some(RECEIVER));
    let [receiver] = receivers.as_slice() else {
        errors.push("Expected exactly one AppAuth redirect receiver".into());
        return errors;
    };
    if receiver.android("exported") != Some("true") || receiver.android("enabled") == Some("false") {
        errors.push("AppAuth redirect receiver must be exported and enabled".into());
    }
    let patterns = [
        ("Google and other mobile callbacks", BTreeMap::from([("scheme", scheme.as_str())])),
        ("Microsoft callback host", BTreeMap::from([("scheme", "msauth"), ("host", scheme.as_str())])),
        ("Desktop Yahoo callback", BTreeMap::from([("scheme", "net.thunderbird"), ("host", "oauth"), ("path", "/yahoo")])),
    ];
    let mut filters = Vec::new();
    for intent in receiver.named("intent-filter") {
        let data: Vec<BTreeMap<&str, &str>> = intent.named("data").map(|node| {
            node.attrs.iter().filter_map(|(key, value)| Some((key.strip_prefix(A)?, value.as_str()))).collect()
        }).collect();
        if intent.named("action").any(|node| node.android("name") == Some("android.intent.action.VIEW"))
            && ["android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"].into_iter()
                .all(|name| intent.named("category").any(|node| node.android("name") == Some(name)))
        {
            filters.push(data.clone());
        }
        for row in data {
            for key in ["scheme", "host"] {
                if let Some(value) = row.get(key).copied().filter(|value| value.starts_with(REGISTERED_BASE) && *value != scheme.as_str()) {
                    errors.push(format!("Receiver contains another variant's registered {key}: {value}"));
                }
            }
        }
    }
    for (label, data) in patterns {
        if !filters.iter().any(|rows| rows.as_slice() == [data.clone()]) {
            let fields: Vec<_> = data.iter().map(|(k,v)| format!("{k:?}: {v:?}")).collect();
            errors.push(format!("{label} missing exact filter: {{{}}}", fields.join(", ")));
        }
    }
    errors
}

pub fn run(args: &[String]) -> Result<()> {
    const USAGE: &str = "Usage: mail-tools oauth (--apk PATH | --manifest PATH) --variant {release|debug|delivery} [--aapt2 PATH]";
    let mut input = None;
    let mut variant = None;
    let mut aapt2 = "aapt2";
    let mut args = args.iter().map(String::as_str);
    while let Some(arg) = args.next() {
        let (key, inline) = arg.split_once('=').map_or((arg, None), |(key, val)| (key, Some(val)));
        if matches!(key, "-h" | "--help") && inline.is_none() { println!("{USAGE}"); return Ok(()); }
        if !matches!(key, "--apk" | "--manifest" | "--variant" | "--aapt2") {
            return Err(format!("Unknown OAuth check argument: {arg}\n{USAGE}").into());
        }
        let value = inline.or_else(|| args.next().filter(|next| !next.starts_with('-')))
            .ok_or_else(|| format!("Missing value for {key}"))?;
        match key {
            "--apk" | "--manifest" => {
                let apk = key == "--apk";
                if input.is_some_and(|(previous, _)| previous != apk) { return Err(USAGE.into()); }
                input = Some((apk, value));
            }
            "--variant" => {
                if !VARIANTS.contains(&value) { return Err(USAGE.into()); }
                variant = Some(value);
            }
            "--aapt2" => aapt2 = value,
            _ => unreachable!(),
        }
    }
    let (apk, path) = input.ok_or(USAGE)?;
    let variant = variant.ok_or(USAGE)?;
    let root = if apk { apk_manifest(aapt2, Path::new(path))? } else {
        let xml = fs::read_to_string(path)?;
        from_xml(roxmltree::Document::parse(&xml)?.root_element())
    };
    let errors = callback_errors(&root, variant);
    if !errors.is_empty() {
        return Err(errors.iter().map(|error| format!("FAIL: {error}")).collect::<Vec<_>>().join("\n").into());
    }
    let (package, scheme) = expected_identity(variant);
    println!("PASS: {package} Google/mobile={scheme} Microsoft host={scheme} Yahoo=/yahoo");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    fn manifest(variant: &str, scheme_override: Option<&str>) -> String {
        let (package, scheme) = expected_identity(variant);
        let scheme = scheme_override.unwrap_or(&scheme);
        let mut xml = format!("<manifest xmlns:android=\"{ANDROID}\" package=\"{package}\"><application><activity android:name=\"{RECEIVER}\" android:exported=\"true\">");
        for data in [
            format!("android:scheme=\"{scheme}\""),
            format!("android:scheme=\"msauth\" android:host=\"{scheme}\""),
            "android:scheme=\"net.thunderbird\" android:host=\"oauth\" android:path=\"/yahoo\"".into(),
        ] {
            xml.push_str(&format!(concat!("<intent-filter><action android:name=\"android.intent.action.VIEW\"/>",
                "<category android:name=\"android.intent.category.DEFAULT\"/>",
                "<category android:name=\"android.intent.category.BROWSABLE\"/><data {}/></intent-filter>"), data));
        }
        xml.push_str("</activity></application></manifest>");
        xml
    }
    fn check(xml: &str, variant: &str) -> Vec<String> {
        callback_errors(&from_xml(roxmltree::Document::parse(xml).unwrap().root_element()), variant)
    }
    #[test]
    fn all_registered_variant_filters() {
        for variant in VARIANTS { assert!(check(&manifest(variant, None), variant).is_empty(), "{variant}"); }
    }
    #[test]
    fn rejects_wrong_variant_filters() {
        let errors = check(&manifest("debug", Some(REGISTERED_BASE)), "debug");
        for part in ["Google", "Microsoft", "another variant"] {
            assert!(errors.iter().any(|e| e.contains(part)), "{part}");
        }
    }
    #[test]
    fn rejects_receiver_and_filter_changes() {
        let xml = manifest("debug", None);
        for (old, new, expected) in [
            ("android:exported=\"true\"", "android:exported=\"false\"", "exported"),
            ("android:host=\"net.thunderbird.android.debug\"", "android:host=\"app.smallthings.email.debug\"", "Microsoft"),
            ("<category android:name=\"android.intent.category.BROWSABLE\"/>", "", "Google"),
            ("android:path=\"/yahoo\"", "android:path=\"/other\"", "Yahoo"),
            ("package=\"app.smallthings.email.debug\"", "package=\"app.smallthings.email\"", "package"),
        ] {
            assert!(check(&xml.replacen(old, new, 1), "debug").iter().any(|e| e.contains(expected)), "{expected}");
        }
    }
    #[test]
    fn parses_aapt2_literal_and_typed_booleans() -> Result<()> {
        for (value, expected) in [("true", "true"), ("false", "false"), ("(type 0x12)0xffffffff", "true"), ("(type 0x12)0x0", "false")] {
            let root = parse_aapt2_xmltree(&format!("E: manifest (line=1)\n  E: application (line=2)\n    E: activity (line=3)\n      A: android:exported(0x01010010)={value}\n"))?;
            assert_eq!(root.children[0].children[0].android("exported"), Some(expected));
        }
        Ok(())
    }
    #[test]
    fn reads_real_aapt2_expanded_namespaces_and_sibling_indentation() -> Result<()> {
        let root = parse_aapt2_xmltree(&format!(r#"N: android={ANDROID}
  E: manifest (line=1)
    A: package="app.smallthings.email.debug" (Raw: "app.smallthings.email.debug")
      E: application (line=10)
          E: activity (line=422)
            A: {ANDROID}:name(0x01010003)="{RECEIVER}" (Raw: "{RECEIVER}")
            A: {ANDROID}:exported(0x01010010)=true
              E: intent-filter (line=426)
                  E: action (line=427)
                    A: {ANDROID}:name(0x01010003)="android.intent.action.VIEW"
                  E: category (line=429)
                    A: {ANDROID}:name(0x01010003)="android.intent.category.DEFAULT"
                  E: category (line=430)
                    A: {ANDROID}:name(0x01010003)="android.intent.category.BROWSABLE"
                  E: data (line=432)
                    A: {ANDROID}:scheme(0x01010027)="net.thunderbird.android"
"#))?;
        let activity = &root.children[0].children[0];
        assert_eq!(activity.android("exported"), Some("true"));
        assert_eq!(activity.children[0].named("category").count(), 2);
        assert!(callback_errors(&root, "debug").iter().any(|e| e.contains("another variant")));
        Ok(())
    }

    #[test]
    fn release_recovery_is_visible_without_enabling_new_system_sender() -> Result<()> {
        let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../..");
        let catalog: serde_json::Value = serde_json::from_slice(&fs::read(
            root.join("config/featureflag/email_mobile_featureflag.catalog.json")
        )?)?;
        let flags = catalog["flags"].as_array().ok_or("Missing flag catalog")?;
        let defaults: BTreeMap<_, _> = flags.iter().map(|flag| {
            Ok((flag["key"].as_str().ok_or("Missing flag key")?, &flag["default"]))
        }).collect::<std::result::Result<_, &str>>()?;
        for (app, overrides) in catalog["overrides"].as_object().ok_or("Missing flag overrides")? {
            let value = |key: &str| overrides["release"].get(key).or_else(|| defaults.get(key).copied()).and_then(serde_json::Value::as_bool);
            assert_eq!(value("display_in_app_notifications"), Some(true), "{app}");
            assert_eq!(value("use_notification_sender_for_system_notifications"), Some(false), "{app}");
        }
        Ok(())
    }
}
