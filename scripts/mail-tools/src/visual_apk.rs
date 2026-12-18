//! Validate isolated visual APK manifests without installing or launching them.

use crate::{apk_size::sha256, oauth::{apk_manifest, Element}, Exit, Result};
use serde_json::{json, Value};
use std::{collections::BTreeSet, path::Path};

const APP: &str = "app.smallthings.email.visual";
const TEST: &str = "app.smallthings.email.visual.tests";
const BLOCKED_PERMISSIONS: &[&str] = &[
    "android.permission.INTERNET",
    "android.permission.READ_CONTACTS",
    "android.permission.CAMERA",
    "android.permission.POST_NOTIFICATIONS",
];
const BLOCKED_COMPONENTS: &[&str] = &[
    "net.openid.appauth.RedirectUriReceiverActivity",
    "net.openid.appauth.AuthorizationManagementActivity",
    "app.smallthings.email.compat.feature.account.oauth.data.loopback.LoopbackOAuthActivity",
    "app.smallthings.email.compat.feature.account.oauth.data.loopback.LoopbackOAuthReturnActivity",
    "app.smallthings.email.compat.feature.settings.import.ui.OAuthFlowActivity",
    "app.smallthings.email.feature.mcp.android.McpProviderService",
];
const SYSTEM_EXPORTS: &[(&str, &str, &str)] = &[
    ("service", "androidx.work.impl.background.systemjob.SystemJobService", "android.permission.BIND_JOB_SERVICE"),
    ("receiver", "androidx.profileinstaller.ProfileInstallReceiver", "android.permission.DUMP"),
    ("receiver", "androidx.work.impl.diagnostics.DiagnosticsReceiver", "android.permission.DUMP"),
];
const TEST_ACTIVITIES: &[&str] = &[
    "androidx.test.core.app.InstrumentationActivityInvoker$BootstrapActivity",
    "androidx.test.core.app.InstrumentationActivityInvoker$EmptyActivity",
    "androidx.test.core.app.InstrumentationActivityInvoker$EmptyFloatingActivity",
];

fn inspect_manifest(root: &Element, test: bool) -> (Vec<String>, Value) {
    let package = if test { TEST } else { APP };
    let mut errors = Vec::new();
    let mut providers = Vec::new();
    let mut exports = Vec::new();
    if root.attrs.get("package").map(String::as_str) != Some(package) {
        errors.push("Wrong package identity".into());
    }
    if root.android("sharedUserId").is_some() {
        errors.push("sharedUserId is forbidden".into());
    }
    for node in root.children.iter().filter(|n| n.tag.starts_with("uses-permission")) {
        if let Some(name) = node.android("name").filter(|name| BLOCKED_PERMISSIONS.contains(name)) {
            errors.push(format!("Forbidden permission: {name}"));
        }
    }
    let applications = root.children.iter().filter(|n| n.tag == "application").collect::<Vec<_>>();
    let [application] = applications.as_slice() else {
        return (vec!["Expected one application".into()], json!({}));
    };
    if !test {
        if application.android("debuggable") != Some("true") {
            errors.push("Visual app must be debuggable".into());
        }
        let markers = application.children.iter().filter(|n| n.tag == "meta-data"
            && n.android("name") == Some("app.smallthings.email.visual.fixture")
            && n.android("value") == Some("true")).count();
        if markers != 1 { errors.push("Missing isolated-fixture marker".into()); }
    }
    let instrumentation = root.children.iter().filter(|node| node.tag == "instrumentation").collect::<Vec<_>>();
    if test {
        match instrumentation.as_slice() {
            [runner] if runner.android("targetPackage") == Some(APP) => {
                if runner.android("name") != Some("androidx.test.runner.AndroidJUnitRunner") {
                    errors.push("Unexpected instrumentation runner".into());
                }
            }
            _ => errors.push(format!("Instrumentation must target only {APP}")),
        }
    } else if !instrumentation.is_empty() {
        errors.push("Application must not declare instrumentation".into());
    }
    for node in &application.children {
        let kind = node.tag.as_str();
        if !matches!(kind, "activity" | "activity-alias" | "service" | "receiver" | "provider") { continue; }
        let name = node.android("name").unwrap_or_default();
        let name = if name.starts_with('.') { format!("{package}{name}") }
                   else if !name.contains('.') { format!("{package}.{name}") }
                   else { name.to_owned() };
        if BLOCKED_COMPONENTS.contains(&name.as_str()) {
            errors.push(format!("Forbidden component: {name}"));
        }
        if kind == "provider" {
            let prefix = format!("{package}.");
            let authorities = node.android("authorities").unwrap_or_default().split(';').collect::<Vec<_>>();
            if authorities.iter().any(|authority| !authority.starts_with(&prefix)) {
                errors.push(format!("Provider authority is not isolated: {name}"));
            }
            providers.extend(authorities);
        }
        let mut has_filters = false;
        for intent in node.children.iter().filter(|n| n.tag == "intent-filter") {
            has_filters = true;
            for data in intent.children.iter().filter(|n| n.tag == "data") {
                let scheme = data.android("scheme").unwrap_or_default();
                if scheme.starts_with("net.thunderbird") || scheme == "msauth" || scheme.to_lowercase().contains("oauth") {
                    errors.push(format!("OAuth callback filter remains: {name}"));
                }
            }
            if intent.children.iter().any(|n| n.tag == "category"
                && n.android("name") == Some("android.intent.category.BROWSABLE")) {
                errors.push(format!("Browsable callback/filter remains: {name}"));
            }
        }
        let enabled = node.android("enabled") != Some("false") && application.android("enabled") != Some("false");
        let exported = node.android("exported").map_or(has_filters, |value| value == "true");
        if enabled && exported {
            let permission = node.android("permission").or_else(|| application.android("permission")).unwrap_or_default();
            exports.push(json!({"kind": kind, "name": name, "permission": permission}));
            if !(SYSTEM_EXPORTS.contains(&(kind, name.as_str(), permission))
                || test && kind == "activity" && TEST_ACTIVITIES.contains(&name.as_str())) {
                errors.push(format!("Unexpected enabled exported component: {name}"));
            }
        }
    }
    if providers.len() != providers.iter().collect::<BTreeSet<_>>().len() {
        errors.push("Duplicate provider authority".into());
    }
    (errors, json!({"package": package, "providers": providers, "enabledExports": exports}))
}

pub fn run(arguments: &[String]) -> Result<()> {
    let (mut app, mut test, mut aapt2) = (None, None, Some("aapt2"));
    let mut args = arguments.iter().map(String::as_str);
    while let Some(arg) = args.next() {
        let (name, inline) = arg.split_once('=').map_or((arg, None), |(k, v)| (k, Some(v)));
        let slot = match name {
            "-h" | "--help" if inline.is_none() => {
                println!("Validate isolated visual APKs before install.\nUsage: mail-tools verify-visual-apk --app-apk APK --test-apk APK [--aapt2 COMMAND]");
                return Ok(());
            }
            "--app-apk" => &mut app,
            "--test-apk" => &mut test,
            "--aapt2" => &mut aapt2,
            _ => return Err(format!("Unknown option: {arg}").into()),
        };
        *slot = Some(inline.or_else(|| args.next().filter(|v| !v.starts_with('-')))
            .ok_or_else(|| format!("{name} requires a value"))?);
    }
    let mut artifacts = Vec::new();
    let mut passed = true;
    for (path, test) in [(app.ok_or("--app-apk is required")?, false), (test.ok_or("--test-apk is required")?, true)] {
        let manifest = apk_manifest(aapt2.unwrap(), Path::new(path))?;
        let (errors, mut details) = inspect_manifest(&manifest, test);
        passed &= errors.is_empty();
        details["path"] = json!(path);
        details["sha256"] = json!(sha256(Path::new(path))?);
        details["errors"] = json!(errors);
        artifacts.push(details);
    }
    println!("{}", serde_json::to_string_pretty(&json!({
        "status": if passed { "passed" } else { "failed" }, "installationVerified": false, "artifacts": artifacts
    }))?);
    if !passed { return Err(Exit { code: 1, message: String::new() }.into()); }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::oauth::parse_aapt2_xmltree;

    #[test]
    fn app_inspection_keeps_isolation_gates() -> Result<()> {
        let dump = r#"E: manifest
  A: package="app.smallthings.email.visual"
  E: application
    A: android:debuggable=true
    E: meta-data
      A: android:name="app.smallthings.email.visual.fixture"
      A: android:value=(type 0x12)0xffffffff
"#;
        let (errors, _) = inspect_manifest(&parse_aapt2_xmltree(dump)?, false);
        assert!(errors.is_empty());
        let unsafe_dump = format!("{dump}    E: provider\n      A: android:name=\".Unsafe\"\n      A: android:authorities=\"app.smallthings.email\"\n      A: android:exported=true\n");
        let (errors, _) = inspect_manifest(&parse_aapt2_xmltree(&unsafe_dump)?, false);
        assert_eq!(errors.len(), 2);
        assert!(errors.iter().any(|error| error.contains("not isolated")));
        assert!(errors.iter().any(|error| error.contains("Unexpected enabled exported")));
        Ok(())
    }
}
