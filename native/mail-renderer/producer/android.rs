// SPDX-License-Identifier: MIT OR Apache-2.0

use crate::{Args, TempDir, digest_file, files, pin, prepare::prepare, run, tree_digest};
use std::{
    env,
    error::Error,
    ffi::OsStr,
    fs,
    path::{Path, PathBuf},
    process::Command,
};

type Result<T> = std::result::Result<T, Box<dyn Error>>;

const TOOLCHAIN: &str = include_str!("../toolchain.txt");
const NDK_REVISION: &str = "27.3.13750724";
// Compiler input only. The historical android28 digest belongs to the
// qualified artifact, not this source build. NDK deployment stays at 28.
const ANDROID_37_R2: &str = "bf1b4387cc7ca94fc6ef684f040d9d16fbf16248e181819f020736ea2053f177";
const TARGETS: [(&str, &str, &str); 4] = [
    ("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"),
    ("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi"),
    ("x86_64", "x86_64-linux-android", "x86_64-linux-android"),
    ("x86", "i686-linux-android", "i686-linux-android"),
];

fn sources(root: &Path) -> Result<String> {
    let mut inputs = ["Cargo.toml", "Cargo.lock", "toolchain.txt"]
        .map(|name| root.join(name)).to_vec();
    for name in ["src", "vendor", "platform/android", "producer", "upstream"] {
        inputs.extend(files(&root.join(name))?);
    }
    tree_digest(root, inputs)
}

fn require_ndk(ndk: &Path) -> Result<PathBuf> {
    let ndk = ndk.canonicalize()?;
    if !fs::read_to_string(ndk.join("source.properties"))?
        .lines()
        .filter_map(|line| line.split_once('='))
        .any(|(key, value)| key.trim() == "Pkg.Revision" && value.trim() == NDK_REVISION)
    {
        return Err("Android NDK r27d is required".into());
    }
    let host = match env::consts::OS {
        "linux" => "linux-x86_64",
        "macos" => "darwin-x86_64",
        other => return Err(format!("Unsupported Android NDK host: {other}").into()),
    };
    Ok(ndk.join("toolchains/llvm/prebuilt").join(host).join("bin"))
}

fn compile_rust(
    root: &Path,
    tools: &Path,
    args: &Args,
    work: &Path,
) -> Result<Vec<(PathBuf, PathBuf)>> {
    prepare(root, args.stylo_crate.as_deref(), args.offline)?;
    let target_dir = if args.serial_scratch {
        work.join("target")
    } else if let Some(path) = env::var_os("CARGO_TARGET_DIR") {
        std::path::absolute(path)?
    } else {
        root.join("target")
    };
    let jobs = env::var_os("BLITZ_JOBS").unwrap_or_else(|| "2".into());
    let mut libraries = Vec::with_capacity(TARGETS.len());
    for (abi, target, clang) in TARGETS {
        let key = target.replace('-', "_");
        let linker = tools.join(format!("{clang}28-clang"));
        let mut cargo = Command::new("cargo");
        cargo
            .current_dir(root)
            .env("CARGO_TARGET_DIR", &target_dir)
            .env(format!("CC_{key}"), &linker)
            .env(format!("CARGO_TARGET_{}_LINKER", key.to_ascii_uppercase()), &linker)
            .arg(format!("+{}", TOOLCHAIN.trim()))
            .args([
                "rustc", "-Z", "build-std=std,panic_unwind",
                "-Z", "build-std-features=panic-unwind,backtrace-trace-only,optimize_for_size",
                "--locked",
            ]);
        if args.offline {
            cargo.arg("--offline");
        }
        cargo
            .args(["--release", "--target", target, "--jobs"])
            .arg(&jobs)
            .args([
                "--lib", "--",
                "-C", "link-arg=-Wl,-z,max-page-size=16384",
                "-C", "link-arg=-Wl,--pack-dyn-relocs=android",
            ]);
        run(&mut cargo)?;

        let abi_target = target_dir.join(target);
        let mut library = abi_target.join("release/libblitz_android_host.so");
        if args.serial_scratch {
            let saved = work.join(format!("{abi}.so"));
            fs::rename(&library, &saved)?;
            // Keep the host build tools in target/release for the next ABI.
            fs::remove_dir_all(&abi_target)?;
            library = saved;
        }
        libraries.push((PathBuf::from(format!("jni/{abi}/libblitz_android_host.so")), library));
    }
    Ok(libraries)
}

fn java_executable() -> PathBuf {
    env::var_os("JAVA_HOME")
        .filter(|home| !home.is_empty())
        .map_or_else(|| PathBuf::from("java"), |home| PathBuf::from(home).join("bin/java"))
}

fn archive(path: &Path, base: &Path, mut entries: Vec<PathBuf>) -> Result<()> {
    entries.sort_unstable_by(|left, right| left.as_os_str().cmp(right.as_os_str()));
    if entries.is_empty() {
        return Err(format!("Refusing to create an empty archive: {}", path.display()).into());
    }
    // Use the same JDK that compiled the bridge, even if PATH has a different jar executable.
    let mut jar = Command::new(java_executable());
    jar.args([
        "-Duser.timezone=UTC", "-m", "jdk.jartool/sun.tools.jar.Main",
        "--create", "--no-manifest", "--date=1980-01-01T00:00:02Z", "--file",
    ])
        .arg(path);
    // Explicit files keep out parent-directory entries and traversal ordering.
    for entry in entries {
        jar.arg("-C").arg(base).arg(entry);
    }
    run(&mut jar)?;
    Ok(())
}

fn archive_permissions(path: &Path) -> std::io::Result<()> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o644))
    }
    #[cfg(not(unix))]
    {
        let _ = path;
        Ok(())
    }
}

fn compile_java(android: &Path, work: &Path, android_jar: &Path, jsoup: &Path) -> Result<PathBuf> {
    for (kind, path, expected) in [
        ("android-37.0 r2", android_jar, ANDROID_37_R2),
        ("jsoup", jsoup, pin("jsoup")?),
    ] {
        if digest_file(path)? != expected {
            return Err(format!("Incorrect compiler classpath input {kind}").into());
        }
    }
    let java = java_executable();
    let version = Command::new(&java).arg("-version").output()?;
    if !version.status.success()
        || ![version.stderr.as_slice(), version.stdout.as_slice()].iter()
            .any(|banner| String::from_utf8_lossy(banner).contains("version \"21."))
    {
        return Err("Renderer Java producer requires JDK 21".into());
    }
    let classes = work.join("classes");
    fs::create_dir(&classes)?;
    let mut java_sources = files(&android.join("src"))?;
    java_sources.retain(|path| path.extension() == Some(OsStr::new("java")));
    java_sources.sort_unstable();
    run(Command::new(java)
        .args([
            "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "8", "-target", "8",
            "-Xlint:all,-options", "-Werror", "-bootclasspath",
        ])
        .arg(android_jar).arg("-classpath").arg(jsoup)
        .arg("-d").arg(&classes).args(java_sources))?;

    let mut entries = Vec::new();
    for class in files(&classes)? {
        if class.extension() == Some(OsStr::new("class")) {
            archive_permissions(&class)?;
            entries.push(class.strip_prefix(&classes)?.to_owned());
        }
    }
    let jar = work.join("classes.jar");
    archive(&jar, &classes, entries)?;
    Ok(jar)
}

// Follow an existing output symlink rather than replacing the link itself. Like the
// previous producer, allow a new output file (including the target of a dangling link).
fn output_path(path: &Path) -> Result<PathBuf> {
    let mut path = std::path::absolute(path)?;
    for _ in 0..40 {
        let parent = path.parent().ok_or("AAR output must be a file")?;
        fs::create_dir_all(parent)?;
        let dest = parent.canonicalize()?.join(path.file_name().ok_or("AAR output must be a file")?);
        match fs::symlink_metadata(&dest) {
            Ok(meta) if meta.is_symlink() => {
                path = dest.parent().unwrap().join(fs::read_link(&dest)?);
            }
            Ok(meta) if meta.is_file() => return Ok(dest),
            Ok(_) => return Err(format!("AAR output is not a file: {}", dest.display()).into()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(dest),
            Err(e) => return Err(e.into()),
        }
    }
    Err("Too many symbolic links in AAR output path".into())
}

pub(crate) fn build(root: &Path, args: &Args) -> Result<()> {
    let out = output_path(args.out.as_deref().ok_or("--out is required")?)?;
    let parent = out.parent().ok_or("AAR output must be a file")?;
    let work = TempDir::new(parent)?;
    let aar = work.path().join("renderer.aar");
    let qualified = !args.from_source && args.prebuilt.is_some() && sources(root)? == pin("sources")?;
    if let Some(prebuilt) = args.prebuilt.as_ref().filter(|_| qualified) {
        // Verify the exact bytes to be published, not a separate read of the input.
        fs::copy(prebuilt, &aar)?;
        if digest_file(&aar)? != pin("aar")? {
            return Err("Incorrect qualified renderer AAR SHA-256".into());
        }
    } else {
        let (Some(ndk), Some(android_jar), Some(jsoup)) =
            (&args.ndk, &args.android_jar, &args.jsoup)
        else {
            return Err("Renderer source build requires Android NDK r27d, platforms;android-37.0 r2 and jsoup 1.24.1".into());
        };
        let android = root.join("platform/android");
        let tools = require_ndk(ndk)?;
        let compiled = compile_java(&android, work.path(), android_jar, jsoup)?;
        let mut entries = compile_rust(root, &tools, args, work.path())?;
        for name in ["AndroidManifest.xml", "proguard.txt"] {
            entries.push((PathBuf::from(name), android.join(name)));
        }
        entries.push((PathBuf::from("classes.jar"), compiled));
        let staging = work.path().join("aar");
        let mut names = Vec::with_capacity(entries.len());
        for (name, source) in entries {
            let destination = staging.join(&name);
            fs::create_dir_all(destination.parent().expect("entry has a parent"))?;
            fs::copy(source, &destination)?;
            archive_permissions(&destination)?;
            names.push(name);
        }
        archive(&aar, &staging, names)?;
    }
    fs::rename(aar, out)?;
    Ok(())
}
