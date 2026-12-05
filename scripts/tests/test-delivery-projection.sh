#!/usr/bin/env bash
# Exercise the actual Zipflinger comparison without running an Android/Gradle build.
set -euo pipefail
lib=$(realpath "${1:?pass the Gradle distribution lib directory containing kotlin-compiler-embeddable}")
zipflinger=$(realpath "${2:?pass the Android Zipflinger JAR}")
root=$(cd "$(dirname "$0")/../.." && pwd)
scratch=$(mktemp -d "${TMPDIR:-.}/projection-test.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
stdlib=("$lib"/kotlin-stdlib-[0-9]*.jar)
annotations=("$lib"/annotations-[0-9]*.jar)
cp="$zipflinger:${stdlib[0]}:${annotations[0]}"
{
    printf '%s\n' 'import com.android.zipflinger.*' 'import java.nio.file.*' 'import java.util.zip.*'
    # Compile the implementation, not a duplicate comparison in the fixture.
    sed -n '/^    private fun matchesPreviousInput(/,/^    }$/p' "$root/app/build.gradle.kts"
    cat <<'KT'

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
KT
} >"$scratch/ProjectionProbe.kt"
java -XX:ActiveProcessorCount=1 -Xmx192m -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$cp" -d "$scratch/probe.jar" "$scratch/ProjectionProbe.kt"
java -XX:ActiveProcessorCount=1 -Xmx64m -cp "$scratch/probe.jar:$cp" ProjectionProbeKt "$scratch"
