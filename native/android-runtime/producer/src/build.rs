//! Build a release DSO from selected portable UI and Mail domains.

use crate::{packaged::{copy_verified, digest, verified, LIBRARY}, runtime_dir, source, Result};
use regex::Regex;
use serde::Deserialize;
use serde_json::json;
use std::{collections::{BTreeMap, BTreeSet}, env, ffi::{OsStr, OsString}, fs,
    os::unix::fs::{symlink, PermissionsExt}, path::{Path, PathBuf}, process::{Command, Stdio}};

const CAPABILITIES: &str = "Java_org_smallthingz_ui_NativeUi_capabilitiesNative";
const TARGETS: [(&str, &str, &str, &str); 4] = [
    ("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android", "AArch64"),
    ("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi", "ARM"),
    ("x86", "i686-linux-android", "i686-linux-android", "Intel 80386"),
    ("x86_64", "x86_64-linux-android", "x86_64-linux-android", "Advanced Micro Devices X86-64"),
];

#[derive(Deserialize)]
struct Component {
    #[serde(default)]
    bit: i64,
    crates: Vec<String>,
    sources: Vec<(String, PathBuf)>,
    exports: Vec<String>,
    #[serde(default)]
    features: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    defines: Vec<String>,
}

#[derive(Deserialize)]
struct Release {
    components: Vec<String>,
    inputs: BTreeMap<PathBuf, String>,
    #[serde(rename = "linuxX86_64")]
    linux_x86_64: String,
}

#[derive(Default)]
struct Args {
    abi: String,
    components: BTreeSet<String>,
    ui_source: Option<PathBuf>,
    engine_source: Option<PathBuf>,
    mail_source: PathBuf,
    toolchain: Option<PathBuf>,
    out: PathBuf,
    rustc: String,
    cargo: String,
    sysroot: Option<PathBuf>,
    readelf: String,
    offline: bool,
    host_prebuilt: Option<PathBuf>,
}

fn parse(args: &[String], registry: &BTreeMap<String, Component>, script: &Path) -> Result<Option<Args>> {
    let mut result = Args {
        mail_source: script.parent().and_then(Path::parent).ok_or("Missing Mail checkout")?.into(),
        rustc: "rustc".into(), cargo: "cargo".into(), readelf: "readelf".into(), ..Args::default()
    };
    let mut out = None;
    let mut args = args.iter().map(String::as_str);
    while let Some(argument) = args.next() {
        let (option, inline) = argument.split_once('=').map_or((argument, None), |(k, v)| (k, Some(v)));
        match option {
            "-h" | "--help" if inline.is_none() => {
                println!("Build one release Android DSO from selected portable UI and Mail domains.\n\
                    Usage: build --abi <arm64-v8a|armeabi-v7a|x86|x86_64|host> --component <name> ... --out <jniLibs root>\n\
                    Options: --ui-source <path> --engine-source <path> --mail-source <path>\n\
                             --toolchain <NDK LLVM prebuilt host> --sysroot <path>\n\
                             --rustc <command> --cargo <command> --readelf <command>\n\
                             --offline --host-prebuilt <path>\n\
                    Components: {}", registry.keys().cloned().collect::<Vec<_>>().join(", "));
                return Ok(None);
            }
            "--offline" if inline.is_none() => result.offline = true,
            "--abi" | "--component" | "--ui-source" | "--engine-source" | "--mail-source" |
            "--toolchain" | "--out" | "--rustc" | "--cargo" | "--sysroot" | "--readelf" |
            "--host-prebuilt" => {
                let value = inline.or_else(|| args.next().filter(|value| !value.starts_with('-')))
                    .ok_or_else(|| format!("{option} requires a value"))?;
                match option {
                    "--abi" => {
                        if value != "host" && !TARGETS.iter().any(|(abi, ..)| *abi == value) {
                            return Err(format!("Unknown ABI: {value}").into());
                        }
                        result.abi = value.into();
                    }
                    "--component" => {
                        if !registry.contains_key(value) {
                            return Err(format!("Unknown component: {value}").into());
                        }
                        result.components.insert(value.into());
                    }
                    "--ui-source" => result.ui_source = Some(value.into()),
                    "--engine-source" => result.engine_source = Some(value.into()),
                    "--mail-source" => result.mail_source = value.into(),
                    "--toolchain" => result.toolchain = Some(value.into()),
                    "--out" => out = Some(PathBuf::from(value)),
                    "--rustc" => result.rustc = value.into(),
                    "--cargo" => result.cargo = value.into(),
                    "--sysroot" => result.sysroot = Some(value.into()),
                    "--readelf" => result.readelf = value.into(),
                    "--host-prebuilt" => result.host_prebuilt = Some(value.into()),
                    _ => unreachable!(),
                }
            }
            _ => return Err(format!("Unknown build argument: {argument}").into()),
        }
    }
    if result.abi.is_empty() { return Err("--abi is required".into()); }
    if result.components.is_empty() { return Err("--component is required".into()); }
    result.out = out.ok_or("--out is required")?;
    Ok(Some(result))
}

fn checked(command: &mut Command) -> Result<()> {
    let status = command.status().map_err(|e| format!("{command:?}: {e}"))?;
    if !status.success() { return Err(format!("{command:?} failed ({status})").into()); }
    Ok(())
}

fn output(command: &mut Command) -> Result<String> {
    let output = command.stderr(Stdio::inherit()).output().map_err(|e| format!("{command:?}: {e}"))?;
    if !output.status.success() { return Err(format!("{command:?} failed ({})", output.status).into()); }
    Ok(String::from_utf8(output.stdout)?)
}

fn check_library(path: &Path, expected: &BTreeSet<&str>, machine: Option<&str>, command: &str) -> Result<Vec<String>> {
    let readelf = |flags: &[&str]| output(Command::new(command).args(flags).arg(path));
    let header = readelf(&["-hW"])?;
    if let Some(machine) = machine {
        if !Regex::new(&format!(r"(?m)Machine:\s*{}\s*$", regex::escape(machine)))?.is_match(&header) {
            return Err("Linked the wrong target architecture".into());
        }
    }
    let dynamic = readelf(&["-dW"])?;
    let mut needed = Regex::new(r"\(NEEDED\).*?\[(.*?)\]")?.captures_iter(&dynamic)
        .map(|c| c[1].to_owned()).collect::<Vec<_>>();
    needed.sort_unstable();
    if !Regex::new(r"\(SONAME\).*?\[(.*?)\]")?.captures_iter(&dynamic)
        .map(|c| c.get(1).unwrap().as_str()).eq([LIBRARY]) {
        return Err("Incorrect aggregate library SONAME".into());
    }
    if machine.is_some() && (needed.iter().any(|lib| !matches!(lib.as_str(), "libc.so" | "libdl.so" | "libm.so"))
        || !needed.iter().any(|lib| lib == "libc.so")) {
        return Err(format!("Unexpected dynamic dependencies: {needed:?}").into());
    }
    let rows = readelf(&["--dyn-syms", "--wide"])?;
    let definition = Regex::new(r"\s(?:GLOBAL|WEAK)\s+DEFAULT\s+\d+\s+")?;
    let exported = rows.lines().filter(|row| definition.is_match(row))
        .filter_map(|row| row.split_whitespace().last()).collect::<BTreeSet<_>>();
    if &exported != expected {
        let difference = exported.symmetric_difference(expected).collect::<Vec<_>>();
        return Err(format!("Unexpected export difference: {difference:?}").into());
    }
    let segments = readelf(&["-lW"])?;
    let mut loads = false;
    let alignment_error = "ELF load segments require congruent offsets and at least 16 KiB alignment";
    for row in segments.lines().filter(|row| row.trim_start().starts_with("LOAD ")) {
        let fields = row.split_whitespace().collect::<Vec<_>>();
        let parse = |field: &str| u64::from_str_radix(field.trim_start_matches("0x"), 16);
        let [_, offset, address, _, ..] = fields.as_slice() else { return Err("Malformed ELF load segment".into()); };
        let alignment = parse(fields.last().unwrap())?;
        if alignment == 0 || (machine.is_some() && alignment < 16384)
            || parse(offset)? % alignment != parse(address)? % alignment {
            return Err(alignment_error.into());
        }
        loads = true;
    }
    if !loads { return Err(alignment_error.into()); }
    Ok(needed)
}

struct Inputs<'a> {
    mask: i64,
    sources: Vec<PathBuf>,
    crates: BTreeSet<&'a str>,
    exports: BTreeSet<&'a str>,
}

fn selected_inputs<'a>(selected: &[(&str, &'a Component)], origins: &BTreeMap<&str, PathBuf>) -> Result<Inputs<'a>> {
    let mut inputs = Inputs {
        mask: 0,
        sources: vec![origins["ui"].join("platform/android/ui_capabilities.cpp")],
        crates: BTreeSet::new(),
        exports: BTreeSet::from([CAPABILITIES]),
    };
    let jni_name = Regex::new(r"\AJava_[A-Za-z0-9_]+\z")?;
    for &(name, component) in selected {
        let bit = component.bit;
        if !(0..(1 << 31)).contains(&bit) || bit & (bit - 1) != 0 || inputs.mask & bit != 0 {
            return Err(format!("Invalid or repeated capability bit for {name}").into());
        }
        inputs.mask |= bit;
        inputs.crates.extend(component.crates.iter().map(String::as_str));
        for (origin, relative) in &component.sources {
            let origin = origins.get(origin.as_str()).ok_or_else(|| format!("Unknown source origin {origin}"))?;
            let path = origin.join(relative);
            if !path.is_file() || !fs::canonicalize(&path)?.starts_with(origin) {
                return Err(format!("Missing registered source {}", path.display()).into());
            }
            inputs.sources.push(path);
        }
        for symbol in &component.exports {
            if !jni_name.is_match(symbol) || !inputs.exports.insert(symbol) {
                return Err(format!("Invalid or repeated JNI name {symbol}").into());
            }
        }
    }
    Ok(inputs)
}

const MANIFEST: &str = r#"[package]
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
exclude = ["engine", "mail-pii", "mail-pii/derive"]

[dependencies]
"#;

const PATCHES: &str = r#"
[patch."https://github.com/SmallThingz/native-ui.git"]
native-ui = { path = "engine/crates/native-ui" }
skia-rs-core = { path = "engine/crates/skia-rs-core" }

[patch.crates-io]
jni-macros = { path = "engine/third_party/jni-macros" }
"#;

fn build_archive(
    work: &Path, crates: &BTreeSet<&str>, origins: &BTreeMap<&str, PathBuf>, args: &Args,
    target: &str, linker: &OsStr, selected: &[(&str, &Component)],
) -> Result<PathBuf> {
    let package = work.join("rust");
    fs::create_dir(&package)?;
    let domains = BTreeMap::from([
        ("mail-backend", origins["mail"].join("native/mail-backend")),
        ("mail-jni", origins["mail"].join("native/mail-jni")),
        ("smallthingz-native-ui", origins["ui"].clone()),
    ]);
    let unknown = crates.iter().filter(|&&name| !domains.contains_key(name)).collect::<Vec<_>>();
    if !unknown.is_empty() { return Err(format!("Unknown Rust domains: {unknown:?}").into()); }
    let mut manifest = MANIFEST.to_owned();
    let mut declarations = Vec::new();
    // Keep the locked graph for every selection. The temporary workspace makes
    // workspace-relative Cargo symbol hashes independent of the checkout path.
    for (name, path) in domains {
        let features = selected.iter().filter_map(|(_, component)| component.features.get(name))
            .flatten().collect::<BTreeSet<_>>();
        let local = package.join(name);
        fs::create_dir(&local)?;
        fs::copy(path.join("Cargo.toml"), local.join("Cargo.toml"))?;
        for source in fs::read_dir(path)? {
            let source = source?;
            let filename = source.file_name();
            if !filename.as_encoded_bytes().starts_with(b".") && filename != "target" && source.path().is_dir() {
                symlink(source.path(), local.join(filename))?;
            }
        }
        let optional = if crates.contains(name) {
            declarations.push(format!("pub use {};", name.replace('-', "_")));
            ""
        } else {
            ", optional = true"
        };
        let features = features.iter().map(serde_json::to_string).collect::<serde_json::Result<Vec<_>>>()?.join(", ");
        manifest.push_str(&format!("{name} = {{ path = {name:?}, features = [{features}]{optional} }}\n"));
    }
    // Resolve the SDK Git dependency and JNI macro patch against the pinned engine.
    // Backend portable formatting is a relative path dependency in the same
    // generated source layout; keep its derive crate beside the backend.
    symlink(origins["mail"].join("native/mail-pii"), package.join("mail-pii"))?;
    symlink(&origins["engine"], package.join("engine"))?;
    manifest.push_str(PATCHES);
    fs::write(package.join("Cargo.toml"), manifest)?;
    fs::copy(runtime_dir().join("Cargo.lock"), package.join("Cargo.lock"))?;
    fs::write(package.join("lib.rs"), declarations.join("\n") + "\n")?;
    let mut flags = Vec::<OsString>::new();
    if args.abi == "host" {
        flags.extend([OsString::from("-C"), "linker-features=-lld".into()]);
    }
    if let Some(sysroot) = &args.sysroot {
        flags.extend([OsString::from("--sysroot"), resolved(sysroot)?.into_os_string()]);
    }
    let target_dir = work.join("target");
    let mut cargo = Command::new(&args.cargo);
    cargo.current_dir(&package)
        .env("RUSTC", &args.rustc)
        .env("CARGO_TARGET_DIR", &target_dir)
        .env("CARGO_ENCODED_RUSTFLAGS", flags.join(OsStr::new("\x1f")))
        .env(format!("CARGO_TARGET_{}_LINKER", target.replace('-', "_").to_uppercase()), linker)
        .args(["build", "--locked"]);
    if args.offline { cargo.arg("--offline"); }
    checked(cargo.args(["--release", "--jobs", "1", "--target", target]))?;
    Ok(target_dir.join(target).join("release/libmail_android_runtime.a"))
}

fn resolved(path: &Path) -> Result<PathBuf> {
    // Resolve existing prefixes even when a toolchain or destination does not
    // exist yet, as Path.resolve(strict=False) did.
    let path = if path.as_os_str().is_empty() { Path::new(".") } else { path };
    let mut resolved = PathBuf::new();
    for part in std::path::absolute(path)?.components() {
        if part == std::path::Component::ParentDir {
            resolved.pop();
        } else {
            resolved.push(part);
            match fs::canonicalize(&resolved) {
                Ok(path) => resolved = path,
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                Err(error) => return Err(error.into()),
            }
        }
    }
    Ok(resolved)
}

fn prefixed(prefix: &str, path: &Path) -> OsString {
    let mut flag = OsString::from(prefix);
    flag.push(path);
    flag
}

pub fn run(arguments: &[String]) -> Result<()> {
    let script = runtime_dir();
    let registry: BTreeMap<String, Component> = serde_json::from_slice(&fs::read(script.join("components.json"))?)?;
    let Some(args) = parse(arguments, &registry, &script)? else { return Ok(()); };
    let names = args.components.iter().map(String::as_str).collect::<Vec<_>>();
    let host = args.abi == "host";
    if let Some(prebuilt) = &args.host_prebuilt {
        let release: Release = serde_json::from_slice(&fs::read(script.join("artifacts.json"))?)?;
        if !host || env::consts::OS != "linux" || env::consts::ARCH != "x86_64"
            || !names.iter().copied().eq(release.components.iter().map(String::as_str)) {
            return Err("Only the registered full Linux x86_64 host composition may be reused".into());
        }
        if args.ui_source.is_some() {
            source::resolve(args.ui_source.as_deref(), true, "source.json")?;
        }
        if args.engine_source.is_some() {
            source::resolve(args.engine_source.as_deref(), true, "engine.json")?;
        }
        crate::packaged::require_producer_inputs(release.inputs.iter().map(|(path, hash)| (path.to_str().unwrap_or_default(), hash.as_str())))?;
        for (name, checksum) in &release.inputs {
            verified(&args.mail_source.join(name), checksum)?;
        }
        copy_verified(prebuilt, &args.out.join("host").join(LIBRARY), &release.linux_x86_64)?;
        println!("{}", json!({"abi": "host", "reuse": true, "sha256": release.linux_x86_64}));
        return Ok(());
    }
    let origins = BTreeMap::from([
        ("ui", fs::canonicalize(source::resolve(args.ui_source.as_deref(), args.offline, "source.json")?)?),
        ("mail", resolved(&args.mail_source)?),
        ("engine", fs::canonicalize(source::resolve(args.engine_source.as_deref(), args.offline, "engine.json")?)?),
    ]);
    let selected = names.iter().map(|&name| (name, &registry[name])).collect::<Vec<_>>();
    let Inputs { mask, sources, crates, exports } = selected_inputs(&selected, &origins)?;
    let (target, machine, clang, clang_cpp, target_linker, mut compile_flags, link_flags) = if host {
        if env::consts::OS != "linux" {
            return Err("The host JNI qualification currently supports Linux".into());
        }
        let version = output(Command::new(&args.rustc).arg("-vV"))?;
        let target = version.lines().find_map(|line| line.strip_prefix("host: ").filter(|value| !value.is_empty()))
            .ok_or("rustc did not report its host target")?.to_owned();
        let clang = env::var_os("CC").unwrap_or_else(|| "cc".into());
        let clang_cpp = env::var_os("CXX").unwrap_or_else(|| "c++".into());
        let jdk = PathBuf::from(env::var_os("JAVA_HOME").ok_or("JAVA_HOME is required for a host build")?);
        let flags = vec!["-Os".into(), prefixed("-I", &jdk.join("include")), prefixed("-I", &jdk.join("include/linux"))];
        (target, None, clang.clone(), clang_cpp, clang, flags, vec![OsString::from("-pthread")])
    } else {
        let toolchain = resolved(args.toolchain.as_deref().ok_or("Android requires --toolchain")?)?.join("bin");
        let (_, target, clang_target, machine) = TARGETS.iter().copied().find(|(abi, ..)| *abi == args.abi).unwrap();
        let flag = OsString::from(format!("--target={clang_target}28"));
        (
            target.to_owned(), Some(machine), toolchain.join("clang").into_os_string(),
            toolchain.join("clang++").into_os_string(), toolchain.join(format!("{clang_target}28-clang")).into_os_string(),
            vec![flag.clone(), "-Oz".into()], vec![flag, "-nostdlib++".into(), "-Wl,-z,max-page-size=16384".into()],
        )
    };
    let directory = resolved(&args.out)?.join(&args.abi);
    fs::create_dir_all(&directory)?;
    let temporary = tempfile::Builder::new().prefix("mail-android-link.").tempdir()?;
    let work = fs::canonicalize(temporary.path())?;
    let archive = build_archive(&work, &crates, &origins, &args, &target, &target_linker, &selected)?;
    let defines = selected.iter().flat_map(|(_, component)| &component.defines).collect::<BTreeSet<_>>();
    let definition = Regex::new(r"\A[A-Z_][A-Z_0-9]*\z")?;
    for define in defines {
        if !definition.is_match(define) {
            return Err("Invalid component compiler definition".into());
        }
        compile_flags.push(format!("-D{define}").into());
    }
    let mut objects = Vec::with_capacity(sources.len());
    for (i, source) in sources.into_iter().enumerate() {
        let cpp = source.extension() == Some(OsStr::new("cpp"));
        let object = work.join(format!("bridge-{i}.o"));
        let mut cc = Command::new(if cpp { &clang_cpp } else { &clang });
        cc.args(&compile_flags).arg(if cpp { "-std=c++17" } else { "-std=c11" });
        if cpp { cc.args(["-fno-exceptions", "-fno-rtti"]); }
        checked(cc.args(["-fPIC", "-ffunction-sections", "-fdata-sections"])
            .arg(format!("-DSTUI_COMPONENT_MASK={mask}"))
            .arg(prefixed("-I", &origins["ui"].join("platform/common/include")))
            .arg(prefixed("-I", &origins["ui"].join("app/mail/common/include")))
            .arg(prefixed("-I", &origins["mail"].join("native/mail-backend/include")))
            .arg("-c").arg(source).arg("-o").arg(&object))?;
        objects.push(object);
    }
    let symbols = work.join("exports.map");
    let mut version_script = String::from("{ global:\n");
    for symbol in &exports {
        version_script.push_str(&format!("    {symbol};\n"));
    }
    version_script.push_str("  local: *;\n};\n");
    fs::write(&symbols, version_script)?;
    let library = work.join(LIBRARY);
    // Force extraction of archive JNI symbols resolved by the JVM; the version
    // script still localizes every unlisted definition.
    let rust_exports = selected.iter().filter(|(_, component)| component.crates.iter().any(|name| name == "mail-jni"))
        .flat_map(|(_, component)| &component.exports).collect::<BTreeSet<_>>();
    let mut link = Command::new(&clang_cpp);
    link.args(link_flags).arg("-shared").args(objects);
    if rust_exports.is_empty() {
        link.arg("-Wl,--exclude-libs,ALL");
    } else {
        link.args(rust_exports.into_iter().map(|symbol| format!("-Wl,--undefined={symbol}")));
    }
    checked(link.arg(&archive).arg(format!("-Wl,-s,-z,defs,-soname,{LIBRARY}"))
        .arg(prefixed("-Wl,--gc-sections,--no-undefined-version,--version-script=", &symbols))
        .args(["-ldl", "-lm", "-o"]).arg(&library))?;
    let needed = check_library(&library, &exports, machine, &args.readelf)?;
    let rustc_version = output(Command::new(&args.rustc).arg("--version"))?;
    let cc_version = output(Command::new(&clang_cpp).arg("--version"))?;
    let mut receipt = json!({
        "abi": args.abi, "rustTarget": target, "api": (!host).then_some(28), "components": names,
        "componentMask": mask, "crates": crates, "rustc": rustc_version.trim(),
        "cc": cc_version.lines().next().ok_or("Compiler did not report a version")?,
        "archiveSha256": digest(&archive)?, "bytes": fs::metadata(&library)?.len(),
        "sha256": digest(&library)?, "exports": exports, "needed": needed
    });
    let staging = tempfile::Builder::new().prefix(".ui-stage-").tempdir_in(&directory)?;
    let destination = staging.path().join(LIBRARY);
    fs::copy(library, &destination)?;
    fs::set_permissions(&destination, fs::Permissions::from_mode(0o644))?;
    fs::rename(destination, directory.join(LIBRARY))?;
    receipt.sort_all_objects();
    println!("{receipt}");
    Ok(())
}
