#!/usr/bin/env python3
"""Verify only by default. The explicit run flag affects the three fixed test packages only."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
HOST = "app.smallthings.email.mcp.tests"
PRIMARY = "app.smallthings.email.mcp.broker"
SECONDARY = PRIMARY + ".other"
PROVIDER = "app.smallthings.email.feature.mcp.android.McpProviderService"
BROKER = "app.smallthings.email.mcp.broker.TestBrokerService"
APPLICATION = "app.smallthings.email.feature.mcp.fixture.McpFixtureApplication"
DISCOVERY = "app.smallthingz.mcp.android.BIND_PROVIDER_V1"
TEST = "app.smallthings.email.feature.mcp.fixture.McpCrossUidBinderTest"

def command(args, timeout=60):
    return subprocess.run(args, check=True, capture_output=True, text=True, timeout=timeout).stdout

def require(condition, message):
    if not condition:
        raise SystemExit(message)

def inspect(path, expected, analyzer, signer):
    path = Path(path).resolve(strict=True)
    root = ET.fromstring(command([analyzer, "manifest", "print", str(path)]))
    require(root.get("package") == expected, "Unexpected APK package")
    require(root.get(ANDROID + "sharedUserId") is None, "Fixture declares a shared UID")
    app = root.find("application")
    require(app is not None, "Missing application")
    require(app.get(ANDROID + "testOnly") == "true", "APK is not test-only")
    require(app.get(ANDROID + "debuggable") == "true", "APK is not debuggable")
    require(app.get(ANDROID + "allowBackup") == "false", "Fixture permits backup")
    require(root.get(ANDROID + "versionName") == "0.1.0", "Unexpected fixture version")
    require(root.get(ANDROID + "versionCode") == "4", "Unexpected fixture version code")
    permissions = {item.get(ANDROID + "name") for item in root
                   if item.tag.startswith("uses-permission")}
    require(not permissions.intersection({"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"}),
            "Fixture has network permission")
    require(not permissions.intersection({"android.permission.CAMERA", "android.permission.POST_NOTIFICATIONS"}),
            "Fixture has an unused camera or notification permission")
    require("android.permission.QUERY_ALL_PACKAGES" not in permissions,
            "Fixture permits broad package visibility")
    # Additional host queries come from the verified androidx.test:runner:1.7.0 manifest.
    runner_queries = {"androidx.test.orchestrator", "androidx.test.services",
                      "com.google.android.apps.common.testing.services"}
    expected_queries = ({PRIMARY, SECONDARY} | runner_queries) if expected == HOST else {HOST}
    queries = [item for query in root.findall("queries") for item in query]
    require(all(item.tag == "package" for item in queries), "Fixture declares non-package visibility queries")
    query_packages = {item.get(ANDROID + "name") for item in queries}
    require(not query_packages.intersection({"app.smallthingz.control", "app.smallthingz.injector"}),
            "Fixture can query a production broker")
    require(len(queries) == len(expected_queries) and query_packages == expected_queries,
            "Fixture package queries exceed its synthetic peer scope")
    actions = {item.get(ANDROID + "name") for item in root.findall(".//action")}
    require(DISCOVERY not in actions, "Fixture is discoverable as a production MCP provider")
    require(not any(item.get(ANDROID + "name") == "android.intent.category.BROWSABLE"
                    for item in root.findall(".//category")), "Fixture has an external browser/OAuth route")
    for activity in app.findall("activity"):
        name = activity.get(ANDROID + "name", "").lower()
        require("redirecturi" not in name and "loopbackoauth" not in name, "Fixture includes OAuth callback activity")
    expected_service = PROVIDER if expected == HOST else BROKER
    services = [item for item in app.findall("service") if item.get(ANDROID + "name") == expected_service]
    require(len(services) == 1 and services[0].get(ANDROID + "exported") == "true",
            "Missing explicit fixture service")
    require(not services[0].findall("intent-filter"), "Fixture service must use explicit binding only")
    if expected == HOST:
        require(app.get(ANDROID + "name") == APPLICATION, "Real application would run in fixture")
        instrumentation = root.find("instrumentation")
        require(instrumentation is not None and instrumentation.get(ANDROID + "targetPackage") == HOST,
                "Instrumentation would target another app")
    signed = command([signer, "verify", "--print-certs", str(path)])
    digests = sorted(set(re.findall(r"Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})", signed)))
    require(len(digests) == 1, "Expected exactly one verified APK signer")
    return {
        "package": expected, "apk": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        "signer_sha256": digests[0].lower(), "query_packages": sorted(query_packages),
    }

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apkanalyzer", required=True)
    parser.add_argument("--apksigner", required=True)
    parser.add_argument("--host", required=True)
    parser.add_argument("--primary", required=True)
    parser.add_argument("--secondary", required=True)
    parser.add_argument("--receipt", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial")
    parser.add_argument("--install-reset-and-run", action="store_true",
                        help="Install only the verified fixtures, clear only fixture host data, run the single test")
    args = parser.parse_args()
    records = [
        inspect(args.host, HOST, args.apkanalyzer, args.apksigner),
        inspect(args.primary, PRIMARY, args.apkanalyzer, args.apksigner),
        inspect(args.secondary, SECONDARY, args.apkanalyzer, args.apksigner),
    ]
    require(len({row["signer_sha256"] for row in records}) == 1, "Fixture APK signing certificates differ")
    receipt = {"verified": True, "executed": False, "artifacts": records}
    path = Path(args.receipt)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(receipt, indent=2) + "\n")
    if args.install_reset_and_run:
        adb = [args.adb] + (["-s", args.serial] if args.serial else [])
        for record in records:
            require(hashlib.sha256(Path(record["apk"]).read_bytes()).hexdigest() == record["sha256"],
                    "APK changed after verification")
            command(adb + ["install", "-t", "-r", record["apk"]], timeout=90)
        cleared = command(adb + ["shell", "pm", "clear", HOST]).strip()
        require(cleared == "Success", "Could not reset dedicated fixture data")
        receipt["executed"] = True
        receipt["result"] = "started"
        path.write_text(json.dumps(receipt, indent=2) + "\n")
        try:
            output = command(adb + [
                "shell", "am", "instrument", "-w", "-r", "-e", "class", TEST,
                HOST + "/androidx.test.runner.AndroidJUnitRunner",
            ], timeout=70)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            receipt["result"] = "failed_or_timed_out"
            path.write_text(json.dumps(receipt, indent=2) + "\n")
            raise SystemExit("Binder fixture invocation failed or timed out")
        finally:
            cleanup_failed = []
            for package in (HOST, PRIMARY, SECONDARY):
                try:
                    stopped = subprocess.run(adb + ["shell", "am", "force-stop", package], check=False,
                                             capture_output=True, text=True, timeout=15)
                    if stopped.returncode != 0:
                        cleanup_failed.append(package)
                except (OSError, subprocess.SubprocessError):
                    cleanup_failed.append(package)
            receipt["cleanup_failed_packages"] = cleanup_failed
            path.write_text(json.dumps(receipt, indent=2) + "\n")
        output_path = path.with_suffix(".instrumentation.txt")
        output_path.write_text(output[:65536])
        receipt["instrumentation_output"] = str(output_path)
        # Instrumentation can return shell exit 0 on test failure.
        passed = "FAILURES!!!" not in output and "INSTRUMENTATION_FAILED" not in output and "OK (1 test)" in output
        receipt["result"] = "passed" if passed else "failed"
        path.write_text(json.dumps(receipt, indent=2) + "\n")
        require(passed, "Binder fixture failed; inspect the bounded instrumentation output")
    print(json.dumps(receipt, indent=2))

if __name__ == "__main__":
    main()
