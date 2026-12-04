#!/usr/bin/env python3
"""Plan/apply the fork rename after every other editor has stopped.

Dry run is the default. Inspect --report before explicitly passing --apply.
External dependencies, legal notices, source provenance and persisted wire
formats are deliberately excluded; this is not a blind search-and-replace.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[1]
SELF = Path(__file__).resolve().relative_to(ROOT).as_posix()
PACKAGE_MAP = (
    ("net.thunderbird", "app.smallthings.email"),
    ("app.k9mail", "app.smallthings.email.compat"),
    ("com.fsck.k9", "app.smallthings.email.legacy"),
)
MODULE_MAP = (
    ("app-thunderbird", "app-email"),
    ("appThunderbird", "appEmail"),
    ("feature/widget/message-list-glance", "feature/widget/message-list-native"),
    (":feature:widget:message-list-glance", ":feature:widget:message-list-native"),
    ("projects.feature.widget.messageListGlance", "projects.feature.widget.messageListNative"),
    ("core/ui/compose/common", "core/ui/native/common"),
    ("projects.core.ui.compose.common", "projects.core.ui.native.common"),
    (":core:ui:compose:common", ":core:ui:native:common"),
)
# These are third-party dependency identities, not the identity of this app.
EXTERNAL_PREFIXES = ("net.thunderbird.components",)
PROTECTED_ROOTS = ("third_party/", "docs/visual-parity/", "docs/verification/", "docs/bugs/", "docs/reviews/", "docs/council/")
LEGAL_NAME = re.compile(r"(license|licence|notice|copying|copyright)", re.I)
LEGAL_TEXT = re.compile(
    r"copyright|spdx-|licensed under|licen[cs]e|all rights reserved", re.I
)
# Preserve legacy import/export compatibility, not product branding.
WIRE_TOKENS = (
    "k9settings", "k9mail_settings", ".k9s", "application/x-k9settings",
    "application/vnd.k9mail", "x-k9mail", "X-K9mail", "X-K9-Mail",
    "K9LOCAL:", "k9mail-signature", "net_thunderbird_android",
    "fallback.k9mail.app", "ehlo.thunderbird.net",
)
URL = re.compile(r"(?:https?|ssh|git)://[^\s<>\"')]+|git@[^\s<>\"')]+")
COMMENT = re.compile(r"/\*.*?\*/|<!--.*?-->", re.S)
QUOTED = re.compile(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])\'')
EXTERNAL = re.compile(
    r"net\.thunderbird\.components(?:[A-Za-z0-9_.$:/-]*)"
)
COMPAT_PATH = re.compile(
    r"/(?:preferences?|storage|mailstore|migration|migrations|serializer|"
    r"serializers|serialization|schema|schemas|upgrader|upgraders)/", re.I
)
TEXT_SUFFIXES = {
    ".kt", ".kts", ".java", ".xml", ".pro", ".properties", ".toml",
    ".gradle", ".md", ".txt", ".json", ".yaml", ".yml", ".sh", ".py",
    ".html", ".css", ".js", ".svg", ".csv", ".cfg", ".conf", ".rules",
}
TEXT_NAMES = {".gitignore", ".gitattributes", "gradlew", "Dockerfile"}


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def source_paths() -> list[Path]:
    raw = subprocess.check_output(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=ROOT,
    )
    return sorted(
        {Path(os.fsdecode(p)) for p in raw.split(b"\0") if p},
        key=lambda p: p.as_posix(),
    )


def is_protected(path: Path) -> bool:
    name = path.as_posix()
    return (
        name == SELF
        or name == "scripts/test_rename_fork.py"
        or name in {"docs/VISUAL_PARITY.md", "docs/UPSTREAM_BUGS.md", "docs/FORK_PROVENANCE.md", "docs/fork/oauth-profiles.md"}
        or name in {"native/android-runtime/engine.json", "native/android-runtime/artifacts.json",
                    "native/android-runtime/components.json"}
        or name.startswith(PROTECTED_ROOTS)
        or (re.search(r"/(?:test|commonTest|androidTest|jvmTest|testFixtures)/(?:resources|assets)/", "/" + name) is not None and "/META-INF/services/" not in name)
        or "/net/thunderbird/components/" in "/" + name
        or (path.suffix not in {".kt", ".java", ".kts", ".gradle", ".pro"} and LEGAL_NAME.search(path.name) is not None)
        or name.startswith("docs/engineering/adr/")
        or name.endswith(("source.json", "verification-metadata.xml"))
    )


def rewrite_plain(value: str) -> str:
    for old, new in PACKAGE_MAP:
        value = re.sub(re.escape(old) + r"(?=[.$/:;\"'\s)]|$)", new, value)
        value = value.replace(old.replace(".", "/") + "/", new.replace(".", "/") + "/")
    # Java package segments cannot use the reserved word native. The Gradle
    # module/accessor may use native; runtime packages and source directories use nativeui.
    for _, package_prefix in PACKAGE_MAP:
        for prior in ("compose", "native"):
            value = value.replace(
                package_prefix + ".core.ui." + prior + ".common",
                package_prefix + ".core.ui.nativeui.common",
            )
            value = value.replace(
                package_prefix.replace(".", "/") + "/core/ui/" + prior + "/common",
                package_prefix.replace(".", "/") + "/core/ui/nativeui/common",
            )
    for old, new in MODULE_MAP:
        value = value.replace(old, new)
    value = value.replace("Thunderbird", "Email").replace("THUNDERBIRD", "EMAIL")
    value = value.replace("K-9 Mail", "Email").replace("K9 Mail", "Email").replace("K-9", "Email")
    value = value.replace("K9Mail", "LegacyMail").replace("K9MAIL", "LEGACY_MAIL")
    value = re.sub(r"\bK9(?=[A-Z_$]|\b)", "LegacyMail", value)
    # Internal module names, resource keys, plugin IDs and package segments.
    value = value.replace("thunderbird", "email")
    value = value.replace('android:scheme="k9mail"', 'android:scheme="${applicationId}"')
    value = value.replace("k9mail", "compat")
    return value


def destination(path: Path) -> Path:
    if is_protected(path):
        name = path.as_posix()
        # Legal bytes and filenames stay exact, but assets must follow their
        # local module/package directory. Historical and external roots stay put.
        local_legal_file = (
            LEGAL_NAME.search(path.name) is not None
            and not name.startswith(PROTECTED_ROOTS + ("docs/",))
            and "/net/thunderbird/components/" not in "/" + name
        )
        if local_legal_file:
            return Path(rewrite_plain(path.parent.as_posix())) / path.name
        return path
    raw = path.as_posix()
    for prefix in EXTERNAL_PREFIXES:
        if prefix.replace(".", "/") + "/" in raw:
            return path
    return Path(rewrite_plain(raw))


def external_symbols(texts: dict[Path, str]) -> set[str]:
    symbols = set()
    pattern = re.compile(
        r"(?m)^\s*import\s+net\.thunderbird\.components\.([\w.]+)"
        r"(?:\s+as\s+(\w+))?"
    )
    for text in texts.values():
        for match in pattern.finditer(text):
            symbol = match.group(2) or match.group(1).rsplit(".", 1)[-1]
            if rewrite_plain(symbol) != symbol:
                symbols.add(symbol)
    return symbols


def rewrite_text(path: Path, text: str, symbols: set[str]) -> tuple[str, list[str]]:
    saved: list[str] = []
    reasons: set[str] = set()
    # Protect external simple names only in files that actually import them.
    symbols = symbols & external_symbols({path: text})

    def protect(value: str, reason: str) -> str:
        if rewrite_plain(value) != value:
            reasons.add(reason)
        token = "\ue000" + str(len(saved)) + "\ue001"
        saved.append(value)
        return token

    # Affiliation copy is product branding, not a copyright or license notice.
    # Keep the resource ID available until screen/resource cleanup removes it.
    text = re.sub(
        r'(<string\b[^>]*\bname="onboarding_welcome_developed_by"[^>]*>).*?(</string>)',
        r"\1\2", text, flags=re.S,
    )

    # Raw mail/resource fixtures are data, not product copy. Keep their references aligned.
    if re.search(r"/(?:test|commonTest|androidTest|jvmTest|testFixtures)/", "/" + path.as_posix()):
        text = QUOTED.sub(
            lambda m: protect(m.group(), "test fixture reference or protocol content")
            if re.search(r"\.(?:eml|mbox|txt|html|json|xml|csv)(?:[\"']|$)|(?:User-Agent|X-Mailer|Message-ID|From|To|Subject):", m.group(), re.I)
            else m.group(), text,
        )

    # Legal block contents stay byte-for-byte, including wrapping.
    text = COMMENT.sub(
        lambda m: protect(m.group(), "legal comment")
        if LEGAL_TEXT.search(m.group()) else m.group(), text
    )
    lines = text.splitlines(keepends=True)
    for index, line in enumerate(lines):
        if LEGAL_TEXT.search(line):
            if path.suffix in {".kt", ".java", ".kts", ".gradle", ".pro"} and not line.lstrip().startswith(("//", "#", "*")):
                lines[index] = QUOTED.sub(
                    lambda m: protect(m.group(), "legal literal") if LEGAL_TEXT.search(m.group()) else m.group(),
                    line,
                )
            else:
                lines[index] = protect(line, "legal line")
    text = "".join(lines)
    text = URL.sub(lambda m: protect(m.group(), "upstream/external URL"), text)
    text = re.sub(
        r"(?m)(?<=uses: )(?!(?:\./|\$))[^\s#]+",
        lambda m: protect(m.group(), "external workflow action"), text,
    )
    if path.suffix in {".kt", ".java"}:
        text = re.sub(r'"k9mail"', lambda m: protect(m.group(), "HTML compatibility prefix"), text)
    text = re.sub(
        r"(?<![A-Za-z0-9_.%+-])[A-Za-z0-9_.%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}",
        lambda m: protect(m.group(), "mail address or fixture identity"), text,
    )
    # Preference arrays store stable protocol-identity keys and profile labels.
    text = re.sub(
        r'<string-array\b[^>]*\bname="client_id_preset_[^"]*"[^>]*>.*?</string-array>',
        lambda m: protect(
            re.sub(r"@(?:string|array|plurals)/[A-Za-z0-9_]+", lambda ref: rewrite_plain(ref.group()), m.group()),
            "protocol identity preference array",
        ),
        text, flags=re.S,
    )
    # Registered schemes belong to OAuth providers, not the local app namespace.
    # Preserve Gradle callback declarations even when a buildConfigField spans lines.
    registration = re.compile(
        r'buildConfigField\s*\([^)]*["\']OAUTH_REDIRECT_SCHEME["\'][^)]*\)'
        r'|^[^\n]*oauthRedirectScheme[^\n]*',
        re.S | re.M,
    )
    text = registration.sub(
        lambda m: QUOTED.sub(
            lambda literal: protect(literal.group(), "registered Gradle OAuth callback"),
            m.group(),
        ),
        text,
    )
    text = re.sub(
        r'android:scheme\s*=\s*["\'](?:net\.thunderbird|app\.k9mail|com\.fsck\.k9)[^"\']*["\']',
        lambda m: protect(m.group(), "registered manifest OAuth callback"),
        text,
    )
    # Serialization schema names are independent of Kotlin property/package names.
    annotation = re.compile(
        r"@(?:field:|get:)?(?:[\w.]+\.)?(?:SerialName|Json|JsonProperty|JsonAlias)\s*\([^)]*\)",
        re.S,
    )
    text = annotation.sub(
        lambda m: QUOTED.sub(
            lambda literal: protect(literal.group(), "serialization annotation literal"),
            m.group(),
        ),
        text,
    )
    json_key = re.compile(r'"(?:\\.|[^"\\])*"\s*:')
    text = json_key.sub(
        lambda m: protect(m.group(), "serialized JSON field name")
        if re.search(r"thunderbird|k9", m.group(), re.I) else m.group(),
        text,
    )
    text = re.sub(
        r"(?:msauth|net\.thunderbird[^:\s\\\"']*|app\.k9mail[^:\s\\\"']*):/+[^\s\\\"'<>]+",
        lambda m: protect(m.group(), "registered OAuth callback URI"), text,
    )
    text = EXTERNAL.sub(lambda m: protect(m.group(), "external dependency identity"), text)
    if symbols:
        expression = re.compile(
            r"\b(?:" + "|".join(re.escape(s) for s in sorted(symbols)) + r")\b"
        )
        text = expression.sub(lambda m: protect(m.group(), "external imported symbol"), text)

    # OAuth registrations and protocol profile values intentionally retain their exact upstream identities.
    if (re.search(r"oauth", path.as_posix(), re.I) and re.search(r"config|profile|client|authentication|resolver", path.as_posix(), re.I)) or re.search(r"user.?agent|client.?identity|protocol.?identity|client.?profile|imap.?client.?info", path.name, re.I) or path.name in {"K9.kt", "LegacyMail.kt", "ClientIdPreset.kt", "ClientIdPreference.kt", "ClientIdentityResolutionTest.kt", "RealImapConnectionTest.kt", "IncomingServerSettingsViewModelTest.kt", "AccountServerSettingsUpdaterTest.kt", "DefaultFeatureFlagCatalogJsonParserTest.kt", "CatalogValidator.kt", "WeblateConfig.kt", "CreateComponent.kt"}:
        text = re.sub(
            r'"""[\s\S]*?"""',
            lambda m: protect(m.group(), "registered profile or schema fixture"), text,
        )
        text = QUOTED.sub(lambda m: protect(m.group(), "OAuth/profile/schema literal"), text)
    elif path.name != "AndroidManifest.xml" and path.suffix not in {".kts", ".gradle"} and COMPAT_PATH.search("/" + path.as_posix()):
        # Stored preference keys, serial names and migration schemas cannot
        # change merely because the Java/Kotlin package changes.
        text = QUOTED.sub(
            lambda m: protect(m.group(), "persisted compatibility literal")
            if re.search(r"k9|thunderbird", m.group(), re.I) else m.group(), text
        )
    for token in WIRE_TOKENS:
        text = text.replace(token, protect(token, "import/export wire token"))
    text = rewrite_plain(text)
    text = text.replace('rootProject.name = "tfa"', 'rootProject.name = "email"')
    # Nested protections are restored in reverse registration order.
    for index in range(len(saved) - 1, -1, -1):
        text = text.replace("\ue000" + str(index) + "\ue001", saved[index])
    return text, sorted(reasons)


def is_text_source(path: Path) -> bool:
    return path.suffix in TEXT_SUFFIXES or path.name in TEXT_NAMES or "/META-INF/services/" in path.as_posix()


def make_plan() -> tuple[dict, list[tuple[Path, Path, bytes, bytes]]]:
    paths = source_paths()
    contents: dict[Path, bytes] = {}
    texts: dict[Path, str] = {}
    skipped = []
    for path in paths:
        absolute = ROOT / path
        if not absolute.exists():
            continue
        if absolute.is_symlink() or not absolute.is_file():
            skipped.append({"path": path.as_posix(), "reason": "symlink/non-file"})
            continue
        data = absolute.read_bytes()
        contents[path] = data
        if is_protected(path):
            skipped.append({"path": path.as_posix(), "reason": "legal/provenance/external/self"})
            continue
        if is_text_source(path):
            try:
                texts[path] = data.decode("utf-8")
            except UnicodeDecodeError:
                skipped.append({"path": path.as_posix(), "reason": "non-UTF8"})
    symbols = external_symbols(texts)
    destinations: dict[Path, Path] = {}
    changes = []
    exceptions = []
    collisions = []
    for path, before in contents.items():
        after = before
        if path in texts:
            transformed, reasons = rewrite_text(path, texts[path], symbols)
            after = transformed.encode("utf-8")
            if reasons:
                exceptions.append({"path": path.as_posix(), "preserved": reasons})
        target = destination(path)
        if target in destinations and destinations[target] != path:
            collisions.append({
                "destination": target.as_posix(),
                "sources": [destinations[target].as_posix(), path.as_posix()],
            })
        destinations[target] = path
        if target != path and (ROOT / target).exists() and target not in contents:
            collisions.append({"destination": target.as_posix(), "reason": "untracked/ignored existing path"})
        if target != path or after != before:
            changes.append((path, target, before, after))
    report = {
        "mode": "dry-run",
        "root": str(ROOT),
        "mapping": dict(PACKAGE_MAP + MODULE_MAP),
        "symbol_rules": {
            "Thunderbird": "Email", "THUNDERBIRD": "EMAIL",
            "K9Mail": "LegacyMail", "K9 class prefix": "LegacyMail",
            "thunderbird internal identifier": "email",
        },
        "external_symbols_preserved": sorted(symbols),
        "changes": [
            {
                "from": a.as_posix(), "to": b.as_posix(),
                "content_changed": old != new,
                "before_sha256": digest(old), "after_sha256": digest(new),
            }
            for a, b, old, new in changes
        ],
        "exceptions": exceptions,
        "protected_files": skipped,
        "collisions": collisions,
        "limitations": [
            "No OAuth registrations or external Maven artifacts are invented.",
            "Upstream URLs, legal notices, components source and third_party provenance remain.",
            "Persisted legacy settings/export literals intentionally retain compatibility.",
            "Stop concurrent editors and builds before applying; review all exceptions.",
            "Run a complete build and migration/import checks after applying.",
        ],
    }
    return report, changes


def apply_changes(changes: list[tuple[Path, Path, bytes, bytes]]) -> str:
    # Refuse if a source changed after the planning pass.
    for source, _, before, _ in changes:
        if (ROOT / source).read_bytes() != before:
            raise RuntimeError(f"Concurrent edit detected: {source}")
    git_dir = Path(subprocess.check_output(
        ["git", "rev-parse", "--absolute-git-dir"], cwd=ROOT, text=True
    ).strip())
    backup = git_dir / "fork-rename-backup.tar.gz"
    if backup.exists() and changes:
        raise RuntimeError(f"Existing backup: preserve it before a second apply: {backup}")
    if not changes:
        return "no changes"
    with tarfile.open(backup, "w:gz") as archive:
        for source, _, _, _ in changes:
            archive.add(ROOT / source, arcname=source.as_posix(), recursive=False)
    # Validate the complete plan before the first mutation. Targets must not
    # overwrite any existing source; that would require a reviewed staged move.
    sources = {source for source, _, _, _ in changes}
    for source, target, _, _ in changes:
        if source != target and target in sources:
            raise RuntimeError(f"Rename chain needs manual review: {source} -> {target}")
    for source, target, _, after in changes:
        src, dst = ROOT / source, ROOT / target
        dst.parent.mkdir(parents=True, exist_ok=True)
        if source != target:
            src.rename(dst)
        if dst.read_bytes() != after:
            dst.write_bytes(after)
    # Remove only empty directories formerly containing moved files.
    parents = {p for s, t, _, _ in changes if s != t for p in (ROOT / s).parents if p != ROOT and ROOT in p.parents}
    for parent in sorted(parents, key=lambda p: len(p.parts), reverse=True):
        try:
            parent.rmdir()
        except OSError:
            pass
    return str(backup)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--apply", action="store_true", help="Apply only after review and stopping other editors")
    mode.add_argument("--dry-run", action="store_true", help="Default; calculate the complete plan without edits")
    parser.add_argument("--report", type=Path, help="Write JSON report (prefer a path outside the working tree)")
    args = parser.parse_args()
    report, changes = make_plan()
    if report["collisions"]:
        if args.report:
            args.report.write_text(json.dumps(report, indent=2) + "\n")
        print(json.dumps({"collisions": report["collisions"]}, indent=2))
        return 2
    if args.apply:
        report["backup"] = apply_changes(changes)
        report["mode"] = "applied"
    if args.report:
        args.report.write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({
        "mode": report["mode"], "changed_files": len(changes),
        "moved_files": sum(source != target for source, target, _, _ in changes),
        "preserved_exception_files": len(report["exceptions"]),
        "collisions": report["collisions"],
        "report": str(args.report) if args.report else None,
    }, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
