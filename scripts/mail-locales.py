#!/usr/bin/env python3
"""Check Mail's packaged Android locales or print their Gradle filter list."""
import argparse
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
VALUES = ROOT / "app/src/main/res/values"


def array(filename, name):
    node = ET.parse(VALUES / filename).find(f"./string-array[@name='{name}']")
    if node is None:
        raise ValueError(f"Missing {name} in {filename}")
    return [item.text or "" for item in node.findall("item")]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--print-filters", action="store_true", help="Print the localeFilters declaration")
    args = parser.parse_args()
    supported = array("arrays_general_settings_values.xml", "supported_languages")
    values = array("arrays_general_settings_values.xml", "language_values")
    entries = array("arrays_general_settings_strings.xml", "language_entries")
    if not supported or supported[0] != "" or len(set(supported)) != len(supported):
        raise ValueError("supported_languages must start with the system default and have unique values")
    if not values or values[0] != "" or len(entries) != len(values):
        raise ValueError("Picker values and labels must have the same length and start at the system default")
    filters = [code.replace("_", "-r") for code in supported[1:]]
    if args.print_filters:
        print("localeFilters += listOf(")
        for code in filters:
            print(f'    "{code}",')
        print(")")
        return
    build = (ROOT / "app/build.gradle.kts").read_text()
    declarations = re.findall(r'\blocaleFilters\s*\+=\s*listOf\(([^)]*)\)', build)
    if len(declarations) != 1:
        raise ValueError("Expected one localeFilters list in app/build.gradle.kts")
    actual = re.findall(r'"([^"]+)"', declarations[0])
    if sorted(actual) != sorted(filters):
        raise ValueError("Packaged locales differ from supported_languages. Regenerate with --print-filters")
    print(f"Verified {len(filters)} packaged locales and {len(entries)} picker labels")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, ET.ParseError) as error:
        sys.exit(str(error))
