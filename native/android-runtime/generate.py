"""Generate Mail's registered platform bindings, notices, and Android libraries."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from packaged import LIBRARY, copy_verified, verified
from ui_source import resolve


def generate_shared_labels(ui, out):
    keys = {"in_progress", "native_theme_title", "native_theme_system", "native_theme_light", "native_theme_dark", "native_dropdown_previous_option"}
    catalogs = ui / "translations"
    if not (catalogs / "en/strings.xml").is_file():
        raise ValueError("Missing default shared catalog")
    for previous in out.glob("values*/shared_labels.xml"):
        previous.unlink()
    for catalog in sorted(catalogs.glob("*/strings.xml")):
        locale = catalog.parent.name
        language, _, region = locale.partition("-")
        qualifier = language + ("-r" + region if region else "")
        directory = out / ("values" if locale == "en" else "values-" + qualifier)
        resources = ET.Element("resources")
        for string in ET.parse(catalog).getroot().findall("string"):
            key = string.get("name")
            if key in keys:
                ET.SubElement(resources, "string", name="email_shared_" + key).text = string.text
        if locale == "en" and len(resources) != len(keys):
            raise ValueError("Missing default shared accessibility or theme label")
        if len(resources):
            directory.mkdir(parents=True, exist_ok=True)
            ET.ElementTree(resources).write(directory / "shared_labels.xml", encoding="utf-8", xml_declaration=True)


def generate_product_english(ui, mail, out):
    """Fill default Mail resources from the pinned product catalog."""
    catalog = ET.parse(ui / "app/mail/translations/en/strings.xml")
    root = catalog.getroot()
    local = set()
    for path in (mail / "app/src/main/res/values").glob("*.xml"):
        for resource in ET.parse(path).getroot():
            local.add((resource.get("type", resource.tag), resource.get("name")))
    # Retired Mail preferences, storage label and folder action remain in the SDK catalog.
    retired = {
        "global_settings_messageview_visible_refile_actions_summary",
        "global_settings_messageview_visible_refile_actions_title",
        "messageview_visible_refile_actions_entries",
        "special_folders_retry",
        "storage_total_a11y",
    }
    for resource in list(root):
        name = resource.attrib["name"]
        if name in retired or (resource.get("type", resource.tag), name) in local:
            root.remove(resource)
    ET.register_namespace("xliff", "urn:oasis:names:tc:xliff:document:1.2")
    destination = out / "values/mail_product_english.xml"
    destination.parent.mkdir(parents=True, exist_ok=True)
    catalog.write(destination, encoding="utf-8", xml_declaration=True)


def generate_bindings(ui, engine, mail, out, release):
    generate_product_english(ui, mail, out / "res")
    generate_shared_labels(ui, out / "res")
    for destination, entry in release["bindings"].items():
        copy_verified(ui / entry["source"], out / destination, entry["sha256"])
    for source, entry in release["legal"].items():
        root = engine if entry.get("repository") == "native-ui" else ui
        verified(root / source, entry["sha256"])
        if "existing" in entry:
            verified(mail / entry["existing"], entry["sha256"])
        else:
            copy_verified(root / source, out / "assets" / entry["asset"], entry["sha256"])


def generate_libraries(ui, engine, mail, out, release, args):
    for source, checksum in release["inputs"].items():
        verified(mail / source, checksum)
    if not set(release["keep"]) <= set((mail / "app/proguard-rules.pro").read_text().splitlines()):
        raise ValueError("Missing native runtime shrinker rules")
    with tempfile.TemporaryDirectory(prefix="mail-android-runtime-") as scratch:
        libraries = args.distribution
        if libraries is None:
            toolchain = args.toolchain
            if toolchain is None:
                ndk = os.environ.get("ANDROID_NDK_HOME")
                if not ndk and args.sdk:
                    ndk = args.sdk / "ndk" / "27.3.13750724"
                if not ndk:
                    raise ValueError("Install Android NDK r27d and supply --sdk, ANDROID_NDK_HOME or --toolchain")
                toolchain = Path(ndk) / "toolchains/llvm/prebuilt/linux-x86_64"
            if not (toolchain / "bin/clang").is_file():
                raise ValueError(f"Missing NDK r27d toolchain at {toolchain}")
            libraries = Path(scratch)
            command = [sys.executable, str(Path(__file__).with_name("build.py")),
                       *(["--offline"] if args.offline else []), "--engine-source", engine,
                       "--ui-source", ui, "--mail-source", mail, "--toolchain", toolchain, "--out", libraries]
            for component in release["components"]:
                command.extend(["--component", component])
            for abi in release["android"]:
                subprocess.run([*command, "--abi", abi], check=True)
        for abi, checksum in release["android"].items():
            verified(libraries / abi / LIBRARY, checksum)
        for abi, checksum in release["android"].items():
            copy_verified(libraries / abi / LIBRARY, out / abi / LIBRARY, checksum)


def main():
    script = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["bindings", "jni"])
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--ui-source", type=Path)
    parser.add_argument("--engine-source", type=Path)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--distribution", type=Path, help="Previously built and registered four-ABI output")
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--sdk", type=Path)
    args = parser.parse_args()
    release = json.loads((script / "artifacts.json").read_text())
    ui = resolve(args.ui_source, args.offline)
    engine = resolve(args.engine_source, args.offline, "engine.json")
    mail = script.parents[1]
    if args.target == "bindings":
        generate_bindings(ui, engine, mail, args.out, release)
    else:
        generate_libraries(ui, engine, mail, args.out, release, args)


if __name__ == "__main__":
    main()
