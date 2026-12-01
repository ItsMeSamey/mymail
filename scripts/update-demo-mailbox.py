"""Regenerate the synthetic demo mailbox index from its EML files."""
import json
from pathlib import Path

MAILBOX = Path(__file__).resolve().parents[1] / "app/src/demoMail/resources/mailbox"
SPECIAL = ("inbox", "drafts", "sent", "spam", "trash", "archive")


def folder_node(folder):
    messages = sorted(path.stem for path in folder.glob("*.eml") if path.is_file())
    children = {}
    if folder.is_dir():
        for child in sorted(folder.iterdir()):
            if child.is_dir() and (node := folder_node(child)) is not None:
                children[child.name] = node
    special = folder.name.lower() in SPECIAL
    if not (special or messages or children):
        return None
    name = folder.name.replace("-", " ").replace("_", " ")
    node = {
        "name": " ".join(word.capitalize() for word in name.split()),
        "type": folder.name.upper() if special else "REGULAR",
        "messageServerIds": messages,
    }
    if children:
        node["subFolders"] = children
    return node


def main():
    folders = list(SPECIAL) + sorted(
        p.name for p in MAILBOX.iterdir() if p.is_dir() and p.name not in SPECIAL
    )
    index = {name: node for name in folders if (node := folder_node(MAILBOX / name)) is not None}
    target = MAILBOX / "contents.json"
    target.write_text(json.dumps(index, indent=4) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
