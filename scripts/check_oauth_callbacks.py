#!/usr/bin/env python3
"""Check registered OAuth callbacks in an actual APK or final packaged manifest.

Never supplies codes, state, credentials, or launches an activity.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
A = "{" + ANDROID + "}"
RECEIVER = "net.openid.appauth.RedirectUriReceiverActivity"
REGISTERED_BASE = "net.thunderbird.android"
APP_BASE = "app.smallthings.email"
VARIANTS = ("release", "debug", "beta", "daily")


def parse_aapt2_xmltree(text):
    """Read aapt2's element/attribute tree, including expanded Android namespaces."""
    root = None
    stack = []
    for line in text.splitlines():
        element = re.match(r"^(\s*)E: ([^\s(]+)", line)
        if element:
            indent = len(element.group(1))
            node = ET.Element(element.group(2))
            while stack and stack[-1][0] >= indent:
                stack.pop()
            if stack:
                stack[-1][1].append(node)
            elif root is None:
                root = node
            stack.append((indent, node))
            continue
        attribute = re.match(r"^\s*A: ([^=]+)=(.*)$", line)
        if attribute and stack:
            name = attribute.group(1).split("(", 1)[0]
            if name.startswith(ANDROID + ":"):
                name = A + name[len(ANDROID) + 1:]
            elif name.startswith("android:"):
                name = A + name[len("android:"):]
            value = attribute.group(2).strip()
            quoted = re.match(r'("(?:[^"\\]|\\.)*")', value)
            typed_boolean = re.fullmatch(r"\(type 0x12\)0x([0-9a-fA-F]+)", value)
            if quoted:
                parsed = json.loads(quoted.group(1))
            elif typed_boolean:
                parsed = "true" if int(typed_boolean.group(1), 16) else "false"
            else:
                parsed = value.split()[0]
            stack[-1][1].set(name, parsed)
    if root is None or root.tag != "manifest":
        raise ValueError("aapt2 did not return an Android manifest")
    return root


def expected_identity(variant):
    suffix = "" if variant == "release" else "." + variant
    return APP_BASE + suffix, REGISTERED_BASE + suffix


def callback_errors(root, variant):
    package, scheme = expected_identity(variant)
    errors = []
    if root.get("package") != package:
        errors.append("APK package does not match selected variant")
    receivers = [node for node in root.iter("activity") if node.get(A + "name") == RECEIVER]
    if len(receivers) != 1:
        return errors + ["Expected exactly one AppAuth redirect receiver"]
    receiver = receivers[0]
    if receiver.get(A + "exported") != "true" or receiver.get(A + "enabled", "true") == "false":
        errors.append("AppAuth redirect receiver must be exported and enabled")
    patterns = (
        ("Google and other mobile callbacks", {"scheme": scheme}),
        ("Microsoft callback host", {"scheme": "msauth", "host": scheme}),
        ("Desktop Yahoo callback", {"scheme": "net.thunderbird", "host": "oauth", "path": "/yahoo"}),
    )
    filters = []
    for intent_filter in receiver.findall("intent-filter"):
        actions = {node.get(A + "name") for node in intent_filter.findall("action")}
        categories = {node.get(A + "name") for node in intent_filter.findall("category")}
        data = [{key[len(A):]: value for key, value in node.attrib.items() if key.startswith(A)}
                for node in intent_filter.findall("data")]
        if "android.intent.action.VIEW" in actions and {
            "android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"
        }.issubset(categories):
            filters.append(data)
        for row in data:
            for key in ("scheme", "host"):
                value = row.get(key, "")
                if value.startswith(REGISTERED_BASE) and value != scheme:
                    errors.append("Receiver contains another variant's registered " + key + ": " + value)
    for label, data in patterns:
        if [data] not in filters:
            errors.append(label + " missing exact filter: " + json.dumps(data, sort_keys=True))
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--apk", type=Path)
    source.add_argument("--manifest", type=Path)
    parser.add_argument("--variant", required=True, choices=VARIANTS)
    parser.add_argument("--aapt2", default="aapt2")
    args = parser.parse_args()
    if args.apk:
        dump = subprocess.check_output(
            [args.aapt2, "dump", "xmltree", str(args.apk), "--file", "AndroidManifest.xml"], text=True,
        )
        root = parse_aapt2_xmltree(dump)
    else:
        root = ET.parse(args.manifest).getroot()
    errors = callback_errors(root, args.variant)
    if errors:
        for error in errors:
            print("FAIL:", error, file=sys.stderr)
        return 1
    package, scheme = expected_identity(args.variant)
    print("PASS:", package, "Google/mobile=" + scheme, "Microsoft host=" + scheme, "Yahoo=/yahoo")
    return 0


if __name__ == "__main__":
    sys.exit(main())
