#!/usr/bin/env python3

import argparse
import os
import sys

from jinja2 import Template

from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "changelog"))
from generate_changelog_json import (  # noqa: E402
    APP_CONFIG,
    extract_release,
    load_existing_index,
    load_release_notes,
    load_schema,
    note_applies,
    release_note_group,
    to_resource_name,
    update_index,
    validate_json,
    write_index_file,
    write_release_file,
)


def render_notes(
    version,
    versioncode,
    application,
    applicationid,
    longform_file,
    print_only=False,
    overwrite=False,
    notesrepo="email/email-notes",
    notesbranch="master",
):
    """Render release notes from email-notes

    Update changelog files based on short release notes from email-notes.
    Render long-form notes to specified file,
    """
    app_config = APP_CONFIG[applicationid]
    yaml_content = load_release_notes(version, notesrepo, notesbranch)

    render_data = {"releases": {}}
    for release in reversed(yaml_content["release"]["releases"]):
        vers = release["version"]
        render_data["releases"][vers] = {}
        render_data["releases"][vers]["version"] = vers
        render_data["releases"][vers]["versioncode"] = int(versioncode)
        render_data["releases"][vers]["application"] = application
        render_data["releases"][vers]["date"] = release["release_date"]
        render_data["releases"][vers]["short_notes"] = {}
        render_data["releases"][vers]["notes"] = {}
        render_data["releases"][vers]["long_notes"] = []
        group = release_note_group(vers)
        for note in yaml_content["notes"]:
            if (group is None or note.get("group") == group) and note_applies(note, application):
                if "note" in note:
                    tag = note["tag"].lower().capitalize()
                    if tag not in render_data["releases"][vers]["notes"]:
                        render_data["releases"][vers]["notes"][tag] = []
                    note_entry = {
                        "text": note["note"].strip(),
                        "issues": note.get("issues", []),
                    }
                    render_data["releases"][vers]["notes"][tag].append(note_entry)
                    render_data["releases"][vers]["long_notes"].append(note["note"].strip())
                if "short_note" in note:
                    tag = note["tag"].lower().capitalize()
                    if tag not in render_data["releases"][vers]["short_notes"]:
                        render_data["releases"][vers]["short_notes"][tag] = []
                    render_data["releases"][vers]["short_notes"][tag].append(
                        note["short_note"].strip()
                    )

    render_files = {
        "changelog": {
            "template": "changelog.txt",
            "outfile": f"./app-metadata/{applicationid}/en-US/changelogs/{versioncode}.txt",
            "render_data": render_data["releases"][version],
            "max_length": 500,
        },
        "changelog_long": {
            "template": "changelog_long.txt",
            "outfile": longform_file,
            "render_data": render_data["releases"][version],
            "autoescape": True,
        },
    }

    if not print_only and not overwrite:
        for config in render_files.values():
            if os.path.exists(config["outfile"]):
                print(
                    f"Error: Release notes already exist: {config['outfile']}. "
                    "Use --overwrite to replace them, or --print to preview without writing.",
                    file=sys.stderr,
                )
                return 1

    template_base = os.path.join(os.path.dirname(sys.argv[0]), "templates")

    for render_file, config in render_files.items():
        with open(os.path.join(template_base, config["template"]), "r") as file:
            template = file.read()
        template = Template(template, autoescape=config.get("autoescape", False))
        rendered = template.render(config["render_data"])
        if render_file == "changelog" or render_file == "changelog_long":
            stripped = rendered.lstrip()
            maxlen = config.get("max_length", float("inf"))
            if print_only:
                print(f"\n==={config['outfile']}===")
                print(stripped)

            if len(stripped) > maxlen:
                print(
                    f"Error: Maximum length of {maxlen} exceeded, {render_file} is {len(stripped)} characters"
                )
                sys.exit(1)

            if not print_only:
                try:
                    output = Path(config["outfile"])
                    output.parent.mkdir(parents=True, exist_ok=True)
                    with output.open("w" if overwrite else "x", encoding="utf-8") as file:
                        file.write(stripped)
                except FileExistsError:
                    print(
                        f"Error: Release notes already exist: {config['outfile']}. "
                        "Use --overwrite to replace them, or --print to preview without writing.",
                        file=sys.stderr,
                    )
                    return 1

    output_dir = Path(app_config["app_dir"]) / "src" / app_config["build_type"] / "res" / "raw"
    schema_dir = Path(__file__).resolve().parents[2] / "schemas"
    release_schema = load_schema(schema_dir / "changelog-release.schema.json")
    index_schema = load_schema(schema_dir / "changelog-index.schema.json")
    release = extract_release(version, int(versioncode), application, yaml_content)
    validate_json(release, release_schema, f"Release {version}")
    index = update_index(load_existing_index(output_dir), release, to_resource_name(version))
    validate_json(index, index_schema, "Changelog index")

    if print_only:
        print(f"\n==={output_dir / (to_resource_name(version) + '.json')}===")
        print(release)
        print(f"\n==={output_dir / 'changelog_index.json'}===")
        print(index)
    else:
        output_dir.mkdir(parents=True, exist_ok=True)
        write_release_file(release, output_dir)
        write_index_file(index, output_dir)

    return 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--print",
        "-p",
        action="store_true",
        help="Only print the processed release notes",
    )
    parser.add_argument(
        "--overwrite",
        action="store_true",
        help="Replace existing store and long-form note files instead of failing",
    )
    parser.add_argument(
        "--repository",
        "-r",
        default="email/email-notes",
        help="Repository or directory to retrieve email-notes from",
    )
    parser.add_argument(
        "--branch",
        "-b",
        default="master",
        help="Branch to retrieve email-notes from",
    )
    parser.add_argument(
        "applicationid",
        type=str,
        choices=APP_CONFIG,
        help="Email release or beta application ID",
    )
    parser.add_argument("version", type=str, help="Version name for this release")
    parser.add_argument(
        "versioncode",
        nargs="?",
        default="0",
        type=str,
        help="Version code for this release",
    )
    parser.add_argument(
        "longform_file",
        type=str,
        nargs="?",
        default="github_notes",
        help="File to render long-form notes to",
    )
    args = parser.parse_args()

    return render_notes(
        args.version,
        args.versioncode,
        "email",
        args.applicationid,
        args.longform_file,
        print_only=args.print,
        overwrite=args.overwrite,
        notesrepo=args.repository,
        notesbranch=args.branch,
    )


if __name__ == "__main__":
    sys.exit(main())
