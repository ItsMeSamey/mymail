#!/usr/bin/env python3
"""Build the Android renderer or stage the exact qualified AAR for identical inputs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import zipfile

from prepare import ROOT, content_digest, prepare

ANDROID = ROOT / "platform/android"
PIN = ROOT / "qualified.json"
TOOLCHAIN = "nightly-2026-11-25"
TARGETS = {
    "arm64-v8a": ("aarch64-linux-android", "aarch64-linux-android"),
    "armeabi-v7a": ("armv7-linux-androideabi", "armv7a-linux-androideabi"),
    "x86_64": ("x86_64-linux-android", "x86_64-linux-android"),
    "x86": ("i686-linux-android", "i686-linux-android"),
}


def sources():
    return content_digest([p for pattern in (
        "Cargo.toml", "Cargo.lock", "src/**/*", "vendor/**/*", "platform/android/**/*",
        "prepare.py", "build.py",
    ) for p in ROOT.glob(pattern) if p.is_file()], ROOT)


def compile_rust(ndk, offline, crate, scratch=None):
    prepare(crate, offline)
    if "Pkg.Revision = 27.3.13750724" not in (ndk / "source.properties").read_text():
        raise SystemExit("Android NDK r27d is required")
    host = {"Linux": "linux-x86_64", "Darwin": "darwin-x86_64"}[platform.system()]
    tools = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    if scratch:
        target_dir = scratch / "target"
    else:
        target_dir = Path(os.environ.get("CARGO_TARGET_DIR", ROOT / "target")).resolve()
    libraries = {}
    for abi, (target, clang) in TARGETS.items():
        key = target.replace("-", "_")
        linker = str(tools / (clang + "28-clang"))
        env = {
            **os.environ, "CARGO_TARGET_DIR": str(target_dir),
            "CC_" + key: linker, "CARGO_TARGET_" + key.upper() + "_LINKER": linker,
        }
        subprocess.run([
            "cargo", "+" + TOOLCHAIN, "rustc", "-Z", "build-std=std,panic_unwind",
            "-Z", "build-std-features=panic-unwind,backtrace-trace-only,optimize_for_size",
            "--locked", *(["--offline"] if offline else []), "--release", "--target", target,
            "--jobs", os.environ.get("BLITZ_JOBS", "2"), "--lib", "--",
            "-C", "link-arg=-Wl,-z,max-page-size=16384",
            "-C", "link-arg=-Wl,--pack-dyn-relocs=android",
        ], cwd=ROOT, env=env, check=True)
        library = target_dir / target / "release/libblitz_android_host.so"
        if scratch:
            library = library.replace(scratch / (abi + ".so"))
            # The AAR's temporary directory owns this tree. Keep the host tools
            # in target/release for the next ABI.
            shutil.rmtree(target_dir / target)
        libraries["jni/" + abi + "/libblitz_android_host.so"] = library
    return libraries


def pack(path, entries):
    with zipfile.ZipFile(path, "w") as out:
        for name, data in sorted(entries.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.external_attr = 0o100644 << 16
            out.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)


def compile_java(work, android_jar, jsoup):
    qualified = json.loads(PIN.read_text())
    for kind, path in (("android28", android_jar), ("jsoup", jsoup)):
        if not path or hashlib.sha256(path.read_bytes()).hexdigest() != qualified[kind]:
            raise SystemExit("Incorrect compiler classpath input " + kind)
    classes = work / "classes"
    classes.mkdir()
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    version = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT).decode()
    if 'version "21.' not in version:
        raise SystemExit("Renderer Java producer requires JDK 21")
    subprocess.run([
        java, "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "8", "-target", "8",
        "-Xlint:all,-options", "-Werror", "-bootclasspath", android_jar, "-classpath", jsoup,
        "-d", classes, *sorted((ANDROID / "src").rglob("*.java")),
    ], check=True)
    archive = work / "classes.jar"
    pack(archive, {p.relative_to(classes).as_posix(): p.read_bytes() for p in classes.rglob("*.class")})
    return archive


def build(args):
    qualified = json.loads(PIN.read_text())
    out = args.out.resolve()
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as directory:
        work = Path(directory)
        aar = work / "renderer.aar"
        if not args.from_source and args.prebuilt and sources() == qualified["sources"]:
            if hashlib.sha256(args.prebuilt.read_bytes()).hexdigest() != qualified["aar"]:
                raise SystemExit("Incorrect qualified renderer AAR SHA-256")
            shutil.copyfile(args.prebuilt, aar)
        else:
            if not args.ndk or not args.jsoup or not args.android_jar:
                raise SystemExit("Renderer source build requires Android NDK r27d, API 28 and jsoup 1.24.1")
            compiled = compile_java(work, args.android_jar, args.jsoup)
            libraries = compile_rust(args.ndk.resolve(), args.offline, args.stylo_crate,
                                     scratch=work if args.serial_scratch else None)
            entries = {name: src.read_bytes() for name, src in libraries.items()}
            for name in ("AndroidManifest.xml", "proguard.txt"):
                entries[name] = (ANDROID / name).read_bytes()
            entries["classes.jar"] = compiled.read_bytes()
            pack(aar, entries)
        aar.replace(out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--prebuilt", type=Path)
    parser.add_argument("--from-source", action="store_true")
    parser.add_argument("--serial-scratch", action="store_true",
                        help="Use a temporary Cargo target beside the AAR and release each ABI's build files after linking")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--ndk", type=Path, default=os.environ.get("ANDROID_NDK_HOME"))
    parser.add_argument("--android-jar", type=Path, default=os.environ.get("ANDROID_JAR"))
    parser.add_argument("--jsoup", type=Path, default=os.environ.get("JSOUP_JAR"))
    parser.add_argument("--stylo-crate", type=Path, default=os.environ.get("MAIL_STYLO_CRATE"))
    build(parser.parse_args())
