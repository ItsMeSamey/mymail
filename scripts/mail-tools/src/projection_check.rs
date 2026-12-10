// SPDX-License-Identifier: Apache-2.0
//! Exercise the actual Zipflinger ABI and failure cleanup without a Gradle build.
use crate::Result;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

const FIXTURE: &str = r#"
fun main(args: Array<String>) {
    val root = Path.of(args.single())
    val current = root.resolve("current.apk")
    val donor = root.resolve("donor.apk")
    val scratch = Files.createDirectory(root.resolve("scratch"))
    fun apk(path: Path, payload: Int) {
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            out.putNextEntry(ZipEntry("classes.dex").apply { time = 1700000000000L })
            out.write(payload)
        }
    }
    fun noProjections() = Files.list(scratch).use { it.findAny().isEmpty }
    apk(current, 1)
    Files.copy(current, donor)
    check(matchesPreviousInput(current, donor, scratch) && noProjections())
    apk(donor, 2)
    check(!matchesPreviousInput(current, donor, scratch) && noProjections())

    // The first projection succeeds; the second cannot be created as a ZIP.
    val blocked = Files.createDirectory(scratch.resolve("previous-entries.zip"))
    val marker = Files.createFile(blocked.resolve("keep"))
    val reference = runCatching {
        val source = ZipSource(donor)
        source.select("classes.dex", "classes.dex")
        ZipArchive(blocked).use { it.setComment(source.comment); it.add(source) }
    }.exceptionOrNull() ?: error("expected a projection error")
    val failure = runCatching { matchesPreviousInput(current, donor, scratch) }.exceptionOrNull()
    check(failure?.javaClass == reference.javaClass)
    check(Files.notExists(scratch.resolve("current-entries.zip")) && Files.isRegularFile(marker))
}
"#;

fn first_jar(directory: &Path, prefix: &str) -> Result<PathBuf> {
    let mut matches = Vec::new();
    for child in fs::read_dir(directory)? {
        let child = child?;
        let name = child.file_name();
        let Some(suffix) = name.to_str().and_then(|name| name.strip_prefix(prefix)) else {
            continue;
        };
        if suffix.ends_with(".jar") && suffix.as_bytes().first().is_some_and(u8::is_ascii_digit) {
            matches.push(child.path());
        }
    }
    matches.sort();
    matches.into_iter().next().ok_or_else(|| {
        format!("No {prefix}[0-9]*.jar in {}", directory.display()).into()
    })
}

fn execute(command: &mut Command) -> Result<()> {
    let status = command.status()?;
    if !status.success() {
        if let Some(code) = status.code() {
            return Err(crate::Exit { code, message: String::new() }.into());
        }
        return Err(format!("{command:?} exited with {status}").into());
    }
    Ok(())
}

pub fn run(args: &[String]) -> Result<()> {
    if matches!(args.first().map(String::as_str), Some("-h" | "--help")) {
        println!("Usage: mail-tools check-delivery-projection GRADLE_LIB ZIPFLINGER_JAR");
        return Ok(());
    }
    let lib = fs::canonicalize(args.first().filter(|arg| !arg.is_empty())
        .ok_or("pass the Gradle distribution lib directory containing kotlin-compiler-embeddable")?)?;
    let zipflinger = fs::canonicalize(args.get(1).filter(|arg| !arg.is_empty())
        .ok_or("pass the Android Zipflinger JAR")?)?;
    let tmp = env::var_os("TMPDIR").filter(|path| !path.is_empty()).map_or_else(|| PathBuf::from("."), PathBuf::from);
    let scratch = tempfile::Builder::new().prefix("projection-test.").rand_bytes(8).tempdir_in(tmp)?;
    let stdlib = first_jar(&lib, "kotlin-stdlib-")?;
    let annotations = first_jar(&lib, "annotations-")?;
    let compile_cp = env::join_paths([&zipflinger, &stdlib, &annotations])?;

    let gradle = fs::read_to_string(crate::repo_root().join("app/build.gradle.kts"))?;
    let mut lines = gradle.lines();
    let start = lines.find(|line| line.starts_with("    private fun matchesPreviousInput("))
        .ok_or("Missing matchesPreviousInput implementation in app/build.gradle.kts")?;
    let mut kotlin = String::from("import com.android.zipflinger.*\nimport java.nio.file.*\nimport java.util.zip.*\n");
    kotlin.push_str(start);
    kotlin.push('\n');
    loop {
        let line = lines.next().ok_or("Unterminated matchesPreviousInput implementation")?;
        kotlin.push_str(line);
        kotlin.push('\n');
        if line == "    }" {
            break;
        }
    }
    kotlin.push_str(FIXTURE);
    let probe = scratch.path().join("ProjectionProbe.kt");
    let jar = scratch.path().join("probe.jar");
    fs::write(&probe, kotlin)?;
    execute(Command::new("java")
        .args(["-XX:ActiveProcessorCount=1", "-Xmx192m", "-cp"]).arg(lib.join("*"))
        .args(["org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-classpath"])
        .arg(compile_cp).arg("-d").arg(&jar).arg(probe))?;
    let run_cp = env::join_paths([&jar, &zipflinger, &stdlib, &annotations])?;
    execute(Command::new("java").args(["-XX:ActiveProcessorCount=1", "-Xmx64m", "-cp"])
        .arg(run_cp).arg("ProjectionProbeKt").arg(scratch.path()))
}
