#!/usr/bin/env python3
"""Build one release Android DSO from selected portable UI and Mail domains."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import platform
import shutil
import subprocess
import tempfile

from ui_source import resolve
from packaged import copy_verified, verified

TARGETS = {
    "arm64-v8a": ("aarch64-linux-android", "aarch64-linux-android", "AArch64"),
    "armeabi-v7a": ("armv7-linux-androideabi", "armv7a-linux-androideabi", "ARM"),
    "x86": ("i686-linux-android", "i686-linux-android", "Intel 80386"),
    "x86_64": ("x86_64-linux-android", "x86_64-linux-android", "Advanced Micro Devices X86-64"),
}
LIBRARY = "libsmallthingz_ui_jni.so"
CAPABILITIES = "Java_org_smallthingz_ui_NativeUi_capabilitiesNative"

def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()

def output(*command):
    return subprocess.check_output(command, text=True)

def check_library(path, expected, machine, readelf):
    header = output(readelf, "-hW", path)
    if machine and not re.search(r"Machine:\s*" + re.escape(machine) + r"\s*$", header, re.MULTILINE):
        raise ValueError("Linked the wrong target architecture")
    dynamic = output(readelf, "-dW", path)
    needed = sorted(re.findall(r"\(NEEDED\).*?\[(.*?)\]", dynamic))
    if re.findall(r"\(SONAME\).*?\[(.*?)\]", dynamic) != [LIBRARY]:
        raise ValueError("Incorrect aggregate library SONAME")
    if machine and (not set(needed) <= {"libc.so", "libdl.so", "libm.so"} or "libc.so" not in needed):
        raise ValueError(f"Unexpected dynamic dependencies: {needed}")
    rows = output(readelf, "--dyn-syms", "--wide", path).splitlines()
    exported = {row.split()[-1] for row in rows if re.search(r"\s(?:GLOBAL|WEAK)\s+DEFAULT\s+\d+\s+", row)}
    if exported != expected:
        raise ValueError(f"Unexpected export difference: {sorted(exported ^ expected)}")
    loads = [r.split() for r in output(readelf, "-lW", path).splitlines() if r.lstrip().startswith("LOAD ")]
    if not loads or any((machine and int(r[-1], 16)<16384) or (int(r[1],16)-int(r[2],16))%int(r[-1],16) for r in loads):
        raise ValueError("ELF load segments require congruent offsets and at least 16 KiB alignment")
    return needed

def selected_inputs(names, registry, origins):
    mask = 0
    sources = [origins["ui"] / "platform/android/ui_capabilities.cpp"]
    crates = set()
    exports = {CAPABILITIES}
    for name in names:
        component = registry[name]
        bit = component.get("bit", 0)
        if bit < 0 or bit >= (1 << 31) or bit & (bit-1) or mask & bit:
            raise ValueError(f"Invalid or repeated capability bit for {name}")
        mask |= bit
        crates.update(component["crates"])
        for origin, relative in component["sources"]:
            path = origins[origin] / relative
            if not path.is_file() or not path.resolve().is_relative_to(origins[origin]):
                raise ValueError(f"Missing registered source {path}")
            sources.append(path)
        for symbol in component["exports"]:
            if not re.fullmatch(r"Java_[A-Za-z0-9_]+", symbol) or symbol in exports:
                raise ValueError(f"Invalid or repeated JNI name {symbol}")
            exports.add(symbol)
    return mask, sources, crates, exports

def build_archive(work, crates, origins, args, target, linker, selected):
    package = work / "rust"
    package.mkdir()
    declarations, dependencies = [], []
    domains = {
        "mail-backend": origins["mail"] / "native/mail-backend",
        "mail-jni": origins["mail"] / "native/mail-jni",
        "smallthingz-native-ui": origins["ui"],
    }
    unknown = crates - domains.keys()
    if unknown:
        raise ValueError(f"Unknown Rust domains: {sorted(unknown)}")
    # Keep the complete locked graph for every selection. Unselected domains are optional.
    for name, path in domains.items():
        features = sorted({feature for component in selected for feature in component.get("features", {}).get(name, [])})
        # Cargo assigns workspace-relative package identities. A temporary workspace
        # keeps each crate's symbol hashes independent of the user's checkout path.
        local = package / name
        local.mkdir()
        shutil.copyfile(path/"Cargo.toml", local/"Cargo.toml")
        for source in path.iterdir():
            if source.is_dir() and not source.name.startswith(".") and source.name != "target":
                (local/source.name).symlink_to(source, target_is_directory=True)
        optional = ", optional = true" if name not in crates else ""
        dependencies.append(f"{name} = {{ path = {json.dumps(name)}, features = {json.dumps(features)}{optional} }}")
        if name in crates:
            declarations.append(f"pub use {name.replace('-', '_')};")
    manifest = """[package]
name = "mail-android-runtime"
version = "0.1.0"
edition = "2021"
publish = false

[lib]
path = "lib.rs"
crate-type = ["staticlib"]

[profile.release]
opt-level = "s"
panic = "abort"
trim-paths = "all"

[workspace]
resolver = "2"
exclude = ["engine"]

[dependencies]
"""
    # Resolve the component SDK's Git dependency from the verified engine checkout.
    # Preserve the JNI macro patch selected by the engine's own workspace.
    (package / "engine").symlink_to(origins["engine"], target_is_directory=True)
    patches = """
[patch."https://github.com/SmallThingz/native-ui.git"]
native-ui = { path = "engine/crates/native-ui" }
skia-rs-core = { path = "engine/crates/skia-rs-core" }

[patch.crates-io]
jni-macros = { path = "engine/third_party/jni-macros" }
"""
    (package / "Cargo.toml").write_text(manifest + "\n".join(dependencies) + "\n" + patches)
    shutil.copyfile(Path(__file__).with_name("Cargo.lock"), package / "Cargo.lock")
    (package / "lib.rs").write_text("\n".join(declarations) + "\n")
    flags = []
    if args.abi == "host":
        flags += ["-C", "linker-features=-lld"]
    if args.sysroot:
        flags.extend(["--sysroot", str(args.sysroot.resolve())])
    env = {**os.environ, "RUSTC": args.rustc, "CARGO_TARGET_DIR": str(work/"target"),
           "CARGO_ENCODED_RUSTFLAGS": "\x1f".join(flags)}
    env["CARGO_TARGET_" + target.replace("-", "_").upper() + "_LINKER"] = str(linker)
    subprocess.run([args.cargo, "build", "--locked", *(["--offline"] if args.offline else []), "--release", "--jobs", "1", "--target", target],
                   check=True, cwd=package, env=env)
    return work/"target"/target/"release/libmail_android_runtime.a"

def main():
    script = Path(__file__).resolve().parent
    registry = json.loads((script / "components.json").read_text())
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--abi", required=True, choices=[*TARGETS, "host"])
    parser.add_argument("--component", required=True, action="append", choices=registry)
    parser.add_argument("--ui-source", type=Path, help="Pinned portable UI checkout")
    parser.add_argument("--engine-source", type=Path, help="Pinned native-ui engine checkout")
    parser.add_argument("--mail-source", default=script.parents[1], type=Path, help="Mail checkout")
    parser.add_argument("--toolchain", type=Path, help="NDK r27d toolchains/llvm/prebuilt/<host>")
    parser.add_argument("--out", required=True, type=Path, help="jniLibs root")
    parser.add_argument("--rustc", default="rustc")
    parser.add_argument("--cargo", default="cargo")
    parser.add_argument("--sysroot", type=Path, help="Optional Rust Android target sysroot")
    parser.add_argument("--readelf", default="readelf")
    parser.add_argument("--offline", action="store_true", help="Require an already-available portable UI checkout")
    parser.add_argument("--host-prebuilt", type=Path, help="Reuse the registered Linux x86_64 host output after verifying its sources")
    args = parser.parse_args()
    if args.host_prebuilt:
        release = json.loads((script/"artifacts.json").read_text())
        if (args.abi != "host" or platform.system() != "Linux" or platform.machine()!="x86_64"
                or sorted(set(args.component)) != release["components"]):
            parser.error("Only the registered full Linux x86_64 host composition may be reused")
        if args.ui_source:
            resolve(args.ui_source, offline=True)
        if args.engine_source:
            resolve(args.engine_source, offline=True, pin_file="engine.json")
        for name, checksum in release["inputs"].items():
            verified(args.mail_source/name, checksum)
        copy_verified(args.host_prebuilt, args.out/"host"/LIBRARY, release["linuxX86_64"])
        print(json.dumps({"abi":"host","reuse":True,"sha256":release["linuxX86_64"]}))
        return
    origins = {"ui": resolve(args.ui_source, args.offline), "mail": args.mail_source.resolve()}
    origins["engine"] = resolve(args.engine_source, args.offline, "engine.json")
    names = sorted(set(args.component))
    mask, sources, crates, exports = selected_inputs(names, registry, origins)
    selected = [registry[name] for name in names]
    host = args.abi == "host"
    if host:
        if platform.system() != "Linux":
            parser.error("The host JNI qualification currently supports Linux")
        target = re.search(r"^host: (.+)$", output(args.rustc, "-vV"), re.MULTILINE)[1]
        clang = os.environ.get("CC", "cc")
        clang_cpp = os.environ.get("CXX", "c++")
        machine = None
        target_linker = clang
        jdk = Path(os.environ["JAVA_HOME"])
        compile_flags = ["-Os", "-I"+str(jdk/"include"), "-I"+str(jdk/"include/linux")]
        link_flags = ["-pthread"]
    else:
        if not args.toolchain:
            parser.error("Android requires --toolchain")
        target, clang_target, machine = TARGETS[args.abi]
        clang = args.toolchain.resolve() / "bin/clang"
        clang_cpp = clang.with_name("clang++")
        target_linker = clang.with_name(clang_target+"28-clang")
        compile_flags = ["--target="+clang_target+"28", "-Oz"]
        link_flags = ["--target="+clang_target+"28", "-nostdlib++", "-Wl,-z,max-page-size=16384"]
    directory = args.out.resolve() / args.abi
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="mail-android-link.") as temp:
        work = Path(temp).resolve()
        archive = build_archive(work, crates, origins, args, target, target_linker, selected)
        component_defines = sorted({define for name in names for define in registry[name].get("defines", [])})
        if any(not re.fullmatch(r"[A-Z_][A-Z_0-9]*", define) for define in component_defines):
            raise ValueError("Invalid component compiler definition")
        compile_flags.extend("-D"+define for define in component_defines)
        objects = []
        for i, source in enumerate(sources):
            cpp = source.suffix == ".cpp"
            obj = work / f"bridge-{i}.o"
            subprocess.run([clang_cpp if cpp else clang, *compile_flags,
                            "-std=c++17" if cpp else "-std=c11", *(["-fno-exceptions","-fno-rtti"] if cpp else []),
                            "-fPIC", "-ffunction-sections", "-fdata-sections", "-DSTUI_COMPONENT_MASK="+str(mask),
                            "-I"+str(origins["ui"]/"platform/common/include"), "-I"+str(origins["ui"]/"app/mail/common/include"), "-I"+str(origins["mail"]/"native/mail-backend/include"),
                            "-c", source, "-o", obj], check=True)
            objects.append(obj)
        symbols = work/"exports.map"
        symbols.write_text("{ global:\n" + "".join(f"    {s};\n" for s in sorted(exports)) + "  local: *;\n};\n")
        library = work/LIBRARY
        # The JVM resolves these symbols at runtime, so no native object references
        # them to pull their definitions out of the Rust static archive.
        rust_exports = sorted({
            symbol for component in selected if "mail-jni" in component["crates"]
            for symbol in component["exports"]
        })
        # Do not hide archive-defined JNI entry points before the version script
        # can export them; the script still localizes every unlisted definition.
        if rust_exports:
            archive_flags = [f"-Wl,--undefined={symbol}" for symbol in rust_exports]
        else:
            archive_flags = ["-Wl,--exclude-libs,ALL"]
        subprocess.run([clang_cpp, *link_flags, "-shared", *objects, *archive_flags, archive,
                        "-Wl,-s,-z,defs,-soname,"+LIBRARY,
                        "-Wl,--gc-sections,--no-undefined-version,--version-script="+str(symbols),
                        "-ldl", "-lm", "-o", library], check=True)
        needed = check_library(library, exports, machine, args.readelf)
        receipt = dict(abi=args.abi, rustTarget=target, api=None if host else 28, components=names, componentMask=mask,
                       crates=sorted(crates), rustc=output(args.rustc, "--version").strip(),
                       cc=output(clang_cpp, "--version").splitlines()[0], archiveSha256=sha(archive),
                       bytes=library.stat().st_size, sha256=sha(library), exports=sorted(exports), needed=needed)
        with tempfile.TemporaryDirectory(dir=directory, prefix=".ui-stage-") as staging:
            dest = Path(staging) / LIBRARY
            shutil.copyfile(library, dest)
            dest.chmod(0o644)
            os.replace(dest, directory / LIBRARY)
    print(json.dumps(receipt, sort_keys=True))

if __name__ == "__main__":
    main()
