#!/usr/bin/env python3
"""Check declared Gradle project references and production compile dependency cycles.

This is a static preflight for this checkout's direct project declarations, not a
Gradle evaluator. Test source sets and test/runtime configurations do not create
production compile edges. Included composite builds have separate project graphs.
"""
from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

COMMENTS_AND_STRINGS = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\x27(?:\\.|[^\x27\\])*\x27|//[^\n]*|/\*[\s\S]*?\*/')
INCLUDES = re.compile(r"\binclude\s*\((.*?)\)", re.S)
PROJECT_CALL = re.compile(
    r'\b(?P<configuration>\w+)\s*\(\s*(?:projects\.(?P<accessor>[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)'
    r'|project\(\s*"(?P<path>:[^"$]+)"\s*\))'
)
TEST_WORD = re.compile(r"\b(?:[A-Za-z_]*Test\w*|test\w*)\b")


def without_comments(text: str) -> str:
    return COMMENTS_AND_STRINGS.sub(
        lambda m: re.sub(r"[^\n]", " ", m.group()) if m.group().startswith(("//", "/*")) else m.group(),
        text,
    )


def structure_only(text: str) -> str:
    return COMMENTS_AND_STRINGS.sub(lambda m: re.sub(r"[^\n]", " ", m.group()), text)


def accessor(path: str) -> str:
    def camel(part: str) -> str:
        pieces = re.split("[-_]", part)
        return pieces[0] + "".join(piece[:1].upper() + piece[1:] for piece in pieces[1:])
    return ".".join(camel(part) for part in path.split(":")[1:])


def project_calls(text: str):
    clean = without_comments(text)
    structure = structure_only(clean)
    calls = {m.start(): m for m in PROJECT_CALL.finditer(clean)}
    events = sorted([(m.start(), m.group()) for m in re.finditer(r"[{}\n;]", structure)] +
                    [(position, "call") for position in calls])
    blocks = []
    boundary = 0
    for position, event in events:
        if event == "call":
            match = calls[position]
            config = match.group("configuration")
            test_scope = any(blocks) or bool(TEST_WORD.search(config))
            compile_edge = not test_scope and (
                config in ("api", "implementation", "compileOnly")
                or config.endswith(("Api", "Implementation", "CompileOnly"))
            )
            yield match, compile_edge, clean.count("\n", 0, position) + 1
        elif event == "{":
            header = clean[boundary:position]
            blocks.append(bool(TEST_WORD.search(header)))
            boundary = position + 1
        elif event == "}":
            if blocks:
                blocks.pop()
            boundary = position + 1
        else:
            boundary = position + 1


def strongly_connected(graph):
    index = 0
    indices, low, stack, on_stack, cycles = {}, {}, [], set(), []
    def visit(node):
        nonlocal index
        indices[node] = low[node] = index
        index += 1
        stack.append(node)
        on_stack.add(node)
        for target in sorted(graph[node]):
            if target not in indices:
                visit(target)
                low[node] = min(low[node], low[target])
            elif target in on_stack:
                low[node] = min(low[node], indices[target])
        if low[node] == indices[node]:
            component = []
            while True:
                target = stack.pop()
                on_stack.remove(target)
                component.append(target)
                if target == node:
                    break
            if len(component) > 1 or node in graph[node]:
                cycles.append(sorted(component))
    for node in sorted(graph):
        if node not in indices:
            visit(node)
    return sorted(cycles)


def check(root):
    settings = without_comments((root / "settings.gradle.kts").read_text())
    modules = set()
    for block in INCLUDES.findall(settings):
        modules.update(re.findall(r'"(:[^"$]+)"', block))
    # This immutable external source checkout is included by native-ui.settings.gradle.
    if (root / "gradle/native-ui.settings.gradle").exists():
        modules.add(":native-ui")
    by_accessor = {accessor(module): module for module in modules}
    graph = {module: set() for module in modules}
    missing, invalid, edges, files = [], [], [], []
    for module in sorted(modules):
        if module == ":native-ui":
            continue
        directory = root / module[1:].replace(":", "/")
        build = directory / "build.gradle.kts"
        if not build.exists():
            build = directory / "build.gradle"
        if not build.exists():
            missing.append(module)
            continue
        files.append((module, build))
    files.append((None, root / "build.gradle.kts"))
    for module, build in files:
        for match, compile_edge, line in project_calls(build.read_text()):
            reference = match.group("path") or match.group("accessor")
            target = match.group("path") or by_accessor.get(match.group("accessor"))
            detail = {"file": str(build.relative_to(root)), "line": line,
                      "configuration": match.group("configuration"), "reference": reference}
            if target not in modules:
                invalid.append(detail)
            elif module and compile_edge:
                graph[module].add(target)
                edges.append({"from": module, "to": target, **detail})
    cycles = strongly_connected(graph)
    cyclic_nodes = set(node for component in cycles for node in component)
    return {"included_modules": len(modules), "checked_build_files": len(files),
            "missing_included_modules": missing, "invalid_project_references": invalid,
            "production_compile_edges": len(edges), "cycles": cycles,
            "cycle_edges": [edge for edge in edges if edge["from"] in cyclic_nodes and edge["to"] in cyclic_nodes]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    result = check(args.root.resolve())
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps({key: value for key, value in result.items() if key != "cycle_edges"}, indent=2))
    return 2 if result["missing_included_modules"] or result["invalid_project_references"] or result["cycles"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
