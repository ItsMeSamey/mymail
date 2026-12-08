"""Generate Mail's registered platform bindings, notices, and Android libraries."""
import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from packaged import LIBRARY, copy_verified, verified
from ui_source import resolve


def catalog_paths(ui, scratch):
    # resolve() verified that this index belongs to a clean checkout at the pin.
    common, product = {}, {}
    missing = []
    env = {**os.environ, "GIT_NO_LAZY_FETCH": "1", "GIT_ALLOW_PROTOCOL": ""}
    git = ["git", "-C", ui]
    files = subprocess.check_output([*git, "ls-files", "-z", "--",
                                     ":(glob)translations/*/strings.xml",
                                     ":(glob)app/mail/translations/*/strings.xml"], env=env)
    for name in files.split(b"\0"):
        if not name:
            continue
        relative = Path(os.fsdecode(name))
        path = ui / relative
        if not path.is_file():
            missing.append(name)
            path = scratch / relative
        catalogs = common if relative.parts[0] == "translations" else product
        catalogs[relative.parent.name] = path
    if "en" not in product or not product.keys() <= common.keys():
        raise ValueError("The pinned SDK needs a default Mail catalog and a Common catalog for each Mail locale")
    if missing:
        # Read skipped files in one operation without populating the SDK worktree.
        result = subprocess.run([*git, "checkout-index", "--ignore-skip-worktree-bits",
                                 f"--prefix={scratch}/", "-z", "--stdin"],
                                input=b"\0".join(missing) + b"\0", env=env)
        if result.returncode:
            raise ValueError(f"Cannot read the pinned translation catalogs from {ui}. "
                             "Supply a complete checkout of the pinned SDK with --ui-source.")
    return common, product


def generate_shared_labels(common, out):
    keys = {"in_progress", "native_theme_title", "native_theme_system", "native_theme_light", "native_theme_dark", "native_dropdown_previous_option"}
    for previous in out.glob("values*/shared_labels.xml"):
        previous.unlink()
    for locale, catalog in sorted(common.items()):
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


# Retired settings stay in the shared catalog for other consumers.
RETIRED = {
    "global_settings_messageview_visible_refile_actions_summary",
    "global_settings_messageview_visible_refile_actions_title",
    "messageview_visible_refile_actions_entries",
    "special_folders_retry",
    "storage_total_a11y",
}

# The shared catalog also retains upstream translations absent in these Android
# configurations. Keep the installed resource fallback for these individual keys.
SHARED_ONLY = {
    "message_list_state_read_message_description": {"br", "ro", "ru"},
    "message_list_state_active_new_message_description": {"el"},
    "message_list_state_active_unread_message_description": {"el"},
    "message_list_state_selected_read_message_description": {"el", "sq"},
    "openpgp_key_created": {"zh"},
    "openpgp_key_title": {"zh"},
    "openpgp_key_using": {"zh"},
    "openpgp_key_using_no_name": {"zh"},
}


# These Android commands keep their default-language fallback. The SDK contains
# local variants for desktop clients that Android did not previously package.
DEFAULT_ONLY = {"check_mail_action", "message_list_state_unread_message_description"}


# Keep the established Android IDs used by sheets, swipe actions and accessibility.
COMMON_ACTION_IDS = {
    "common_ok": "okay_action",
    "common_cancel": "cancel_action",
    "common_delete": "delete_action",
    "common_select": "swipe_action_select",
}


def generate_product_resources(common, product, mail, out):
    ET.register_namespace("xliff", "urn:oasis:names:tc:xliff:document:1.2")
    previous = set(out.glob("values-*/mail_product.xml"))
    for locale, path in sorted(product.items()):
        # Resource qualifiers use Android's historical language codes (iw, in)
        # and -r for the region, while the SDK catalogs are named en-GB, etc.
        directory = "values" if locale == "en" else "values-" + locale.replace("-", "-r", 1)
        local = {
            (r.get("type", r.tag), r.get("name"))
            for source in (mail / "app/src/main/res" / directory).glob("*.xml")
            for r in ET.parse(source).getroot()
        }
        catalog = ET.parse(path)
        root = catalog.getroot()
        root[:] = [r for r in root if r.tag != "string" or r.get("name") not in COMMON_ACTION_IDS.values()]
        for caption in ET.parse(common[locale]).getroot().findall("string"):
            resource_id = COMMON_ACTION_IDS.get(caption.get("name"))
            if resource_id is not None:
                caption.set("name", resource_id)
                root.append(caption)
        root[:] = [
            r for r in root
            if r.attrib["name"] not in RETIRED
            and (locale == "en" or r.attrib["name"] not in DEFAULT_ONLY)
            and locale not in SHARED_ONLY.get(r.attrib["name"], ())
            and (r.get("type", r.tag), r.attrib["name"]) not in local
        ]
        if not len(root) and locale != "en":
            continue
        filename = "mail_product_english.xml" if locale == "en" else "mail_product.xml"
        destination = out / directory / filename
        destination.parent.mkdir(parents=True, exist_ok=True)
        catalog.write(destination, encoding="utf-8", xml_declaration=True)
        previous.discard(destination)
    for stale in previous:
        stale.unlink()


def generate_resources(ui, mail, out):
    with tempfile.TemporaryDirectory(prefix="mail-sdk-catalogs-") as scratch:
        common, product = catalog_paths(ui, Path(scratch))
        generate_product_resources(common, product, mail, out)
        generate_shared_labels(common, out)


def generate_bindings(ui, engine, mail, out, release):
    # Gradle stages these two generated source trees wholesale. Reconcile them
    # to the verified manifest even on incremental builds and empty selections.
    languages = ("java", "kotlin")
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out, prefix=".bindings-") as scratch:
        stage = Path(scratch)
        for lang in languages:
            target = out / lang
            if target.is_symlink() or (target.exists() and not target.is_dir()):
                raise ValueError(f"Expected a generated binding directory: {target}")
            (stage / lang).mkdir()
        for destination, entry in release["bindings"].items():
            path = Path(destination)
            if (len(path.parts) < 2 or path.parts[0] not in languages or ".." in path.parts
                    or path.as_posix() != destination):
                raise ValueError(f"Invalid binding destination: {destination}")
            copy_verified(ui / entry["source"], stage / path, entry["sha256"])

        generate_resources(ui, mail, out / "res")
        for source, entry in release["legal"].items():
            root = engine if entry.get("repository") == "native-ui" else ui
            verified(root / source, entry["sha256"])
            if "existing" in entry:
                verified(mail / entry["existing"], entry["sha256"])
            else:
                copy_verified(root / source, out / "assets" / entry["asset"], entry["sha256"])

        # Same-filesystem renames; keep both previous trees until publication
        # succeeds. Never prune sibling resources, assets or checked-in sources.
        with ExitStack() as rollback:
            for lang in languages:
                target = out / lang
                previous = stage / ("old-" + lang)
                if target.exists():
                    target.rename(previous)
                    rollback.callback(previous.rename, target)
                (stage / lang).rename(target)
                rollback.callback(target.rename, stage / lang)
            rollback.pop_all()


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
