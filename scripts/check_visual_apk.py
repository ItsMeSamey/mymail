#!/usr/bin/env python3
"""Validate isolated visual APKs before install. Never launches or modifies a package."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
from check_oauth_callbacks import A, parse_aapt2_xmltree

APP = "app.smallthings.email.visual"
TEST = APP + ".tests"
BLOCKED_PERMISSIONS = {"android.permission." + p for p in (
    "INTERNET", "READ_CONTACTS", "CAMERA", "POST_NOTIFICATIONS")}
BLOCKED_COMPONENTS = {
    "net.openid.appauth.RedirectUriReceiverActivity",
    "net.openid.appauth.AuthorizationManagementActivity",
    "app.smallthings.email.compat.feature.account.oauth.data.loopback.LoopbackOAuthActivity",
    "app.smallthings.email.compat.feature.account.oauth.data.loopback.LoopbackOAuthReturnActivity",
    "app.smallthings.email.compat.feature.settings.import.ui.OAuthFlowActivity",
    "app.smallthings.email.feature.mcp.android.McpProviderService",
}
SYSTEM_EXPORTS = {
    ("service", "androidx.work.impl.background.systemjob.SystemJobService", "android.permission.BIND_JOB_SERVICE"),
    ("receiver", "androidx.profileinstaller.ProfileInstallReceiver", "android.permission.DUMP"),
    ("receiver", "androidx.work.impl.diagnostics.DiagnosticsReceiver", "android.permission.DUMP"),
}
TEST_ACTIVITIES = {
    "androidx.test.core.app.InstrumentationActivityInvoker$BootstrapActivity",
    "androidx.test.core.app.InstrumentationActivityInvoker$EmptyActivity",
    "androidx.test.core.app.InstrumentationActivityInvoker$EmptyFloatingActivity",
}

def qualified(name, package):
    return package + name if name.startswith(".") else package + "." + name if "." not in name else name

def inspect_manifest(root, test=False):
    package = TEST if test else APP
    errors, providers, exports = [], [], []
    if root.get("package") != package: errors.append("Wrong package identity")
    if root.get(A + "sharedUserId") is not None: errors.append("sharedUserId is forbidden")
    for node in list(root):
        if node.tag.startswith("uses-permission") and node.get(A + "name") in BLOCKED_PERMISSIONS:
            errors.append("Forbidden permission: " + node.get(A + "name"))
    apps = root.findall("application")
    if len(apps) != 1: return ["Expected one application"], {}
    application = apps[0]
    if not test and application.get(A + "debuggable") != "true":
        errors.append("Visual app must be debuggable")
    if not test:
        marker = [n for n in application.findall("meta-data")
                  if n.get(A + "name") == APP + ".fixture" and n.get(A + "value") == "true"]
        if len(marker) != 1: errors.append("Missing isolated-fixture marker")
    instrumentation = root.findall("instrumentation")
    if test:
        if len(instrumentation) != 1 or instrumentation[0].get(A + "targetPackage") != APP:
            errors.append("Instrumentation must target only " + APP)
        elif instrumentation[0].get(A + "name") != "androidx.test.runner.AndroidJUnitRunner":
            errors.append("Unexpected instrumentation runner")
    elif instrumentation:
        errors.append("Application must not declare instrumentation")
    for node in application:
        if node.tag not in {"activity", "activity-alias", "service", "receiver", "provider"}: continue
        name = qualified(node.get(A + "name", ""), package)
        if name in BLOCKED_COMPONENTS: errors.append("Forbidden component: " + name)
        if node.tag == "provider":
            authorities = node.get(A + "authorities", "").split(";")
            providers.extend(authorities)
            if not authorities or any(not x.startswith(package + ".") for x in authorities):
                errors.append("Provider authority is not isolated: " + name)
        filters = node.findall("intent-filter")
        for intent in filters:
            for data in intent.findall("data"):
                scheme = data.get(A + "scheme", "")
                if scheme.startswith("net.thunderbird") or scheme == "msauth" or "oauth" in scheme.lower():
                    errors.append("OAuth callback filter remains: " + name)
            if any(x.get(A + "name") == "android.intent.category.BROWSABLE" for x in intent.findall("category")):
                errors.append("Browsable callback/filter remains: " + name)
        enabled = node.get(A + "enabled", "true") != "false" and application.get(A + "enabled", "true") != "false"
        exported = node.get(A + "exported", "true" if filters else "false") == "true"
        if enabled and exported:
            permission = node.get(A + "permission", application.get(A + "permission", ""))
            exports.append({"kind": node.tag, "name": name, "permission": permission})
            allowed = (node.tag, name, permission) in SYSTEM_EXPORTS
            if test and node.tag == "activity" and name in TEST_ACTIVITIES:
                allowed = True
            if not allowed: errors.append("Unexpected enabled exported component: " + name)
    if len(providers) != len(set(providers)): errors.append("Duplicate provider authority")
    return errors, {"package": package, "providers": providers, "enabledExports": exports}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app-apk", type=Path, required=True)
    parser.add_argument("--test-apk", type=Path, required=True)
    parser.add_argument("--aapt2", default="aapt2")
    args = parser.parse_args()
    report = {"status": "passed", "installationVerified": False, "artifacts": []}
    for path, test in ((args.app_apk, False), (args.test_apk, True)):
        tree = subprocess.check_output([args.aapt2, "dump", "xmltree", str(path), "--file", "AndroidManifest.xml"], text=True)
        errors, details = inspect_manifest(parse_aapt2_xmltree(tree), test)
        details.update(path=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest(), errors=errors)
        report["artifacts"].append(details)
        if errors: report["status"] = "failed"
    print(json.dumps(report, indent=2))
    return 0 if report["status"] == "passed" else 1

if __name__ == "__main__":
    sys.exit(main())
