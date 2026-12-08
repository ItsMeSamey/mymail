import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.FilterConfiguration
import com.android.build.api.variant.ResValue
import com.android.zipflinger.Entry
import com.android.zipflinger.ZipArchive
import com.android.zipflinger.ZipSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.ArrayDeque
import java.util.TreeMap
import java.util.zip.ZipEntry
import javax.inject.Inject
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.dependency.guard)
    alias(libs.plugins.spotless)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover) apply false
}

@CacheableTask
abstract class CompressDeliveryApks : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputApks: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val zipalign: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val aapt2: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val appTextResources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val textSymbols: DirectoryProperty

    @get:Classpath
    abstract val archiveTools: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputApks: DirectoryProperty

    @get:Internal
    lateinit var transform: ArtifactTransformationRequest<CompressDeliveryApks>

    @get:Inject
    abstract val files: FileSystemOperations

    @get:Inject
    abstract val processes: ExecOperations

    private fun translatedLabels(): Set<String> {
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        return buildSet {
            for (file in appTextResources.files) {
                val children = parser.parse(file).documentElement.childNodes
                for (index in 0 until children.length) {
                    val label = children.item(index) as? org.w3c.dom.Element ?: continue
                    if (label.tagName in setOf("string", "plurals") && label.getAttribute("translatable") != "false") {
                        add("${label.tagName}/${label.getAttribute("name")}")
                    }
                }
            }
        }
    }

    private fun dumpResources(vararg args: Any): String {
        val stdout = ByteArrayOutputStream()
        processes.exec {
            commandLine(aapt2.get().asFile, "dump", *args)
            standardOutput = stdout
        }
        return stdout.toString(Charsets.UTF_8.name())
    }

    private fun optimizeLabels(input: Path, scratch: Path, labels: Set<String>): Path {
        val table = dumpResources("resources", "--no-values", input.toFile())
        val symbols = textSymbols.file("${input.fileName}.txt").get().asFile
        symbols.parentFile.mkdirs()
        symbols.writeText(table)
        if (dumpResources("overlayable", input.toFile()).isNotBlank()) return input
        val manifest = dumpResources("xmltree", input.toFile(), "--file", "AndroidManifest.xml")
        val exposed = Regex("@(0x[0-9a-fA-F]+)").findAll(manifest).map { it.groupValues[1] }.toSet()
        val keep = mutableListOf<String>()
        var selected = 0
        for (line in table.lineSequence().filter { it.startsWith("    resource ") }) {
            val fields = line.trim().split(Regex("""\s+"""), limit = 4)
            check(fields.size >= 3) { "Unexpected AAPT2 resource: $line" }
            val id = fields[1]
            val name = fields[2]
            if (name in labels && id !in exposed && fields.size == 3) selected++ else keep += "$name#no_collapse"
        }
        if (selected == 0) return input
        val config = scratch.resolve("text.cfg").toFile()
        config.writeText(keep.joinToString("\n", postfix = "\n"))
        val optimized = scratch.resolve("text.apk")
        processes.exec {
            commandLine(aapt2.get().asFile, "optimize", "--collapse-resource-names", "--deduplicate-entry-values",
                "--resources-config-path", config, "-o", optimized.toFile(), input.toFile())
        }
        return optimized
    }

    private fun matchesPreviousInput(input: Path, previous: Path, scratch: Path): Boolean {
        val current = ZipSource(input)
        val donor = ZipSource(previous)
        val names = current.entries().keys
        val nativeLibrary = Regex("""lib/[^/]+/[^/]+\.so""")
        val methods = setOf(ZipEntry.STORED, ZipEntry.DEFLATED)
        if (current.entries().values.any { it.compressionFlag.toInt() !in methods }) return false
        val others = donor.entries().keys
        if (!others.containsAll(names) || (others - names).any { !nativeLibrary.matches(it) }) return false

        val orderedNames = names.sorted()
        // Write the same projection as the packager, including compressed bytes and entry attributes.
        fun project(source: ZipSource, output: Path) {
            for (name in orderedNames) source.select(name, name)
            ZipArchive(output).use { archive ->
                archive.setComment(source.comment)
                archive.add(source)
            }
        }
        val here = scratch.resolve("current-entries.zip")
        val there = scratch.resolve("previous-entries.zip")
        try {
            project(current, here)
            project(donor, there)
            return Files.mismatch(here, there) == -1L
        } finally {
            // Do not retain both APK projections while reordering and aligning. Outer cleanup retries failed unlinks.
            here.toFile().delete()
            there.toFile().delete()
        }
    }

    private fun orderResourcesForAlignment(input: Path, output: Path, resourceApk: Path, payload: Path = input) {
        val source = ZipSource(payload)
        val afterTable = ZipSource(payload)
        val table = ZipSource(resourceApk)
        val tableName = "resources.arsc"
        table.select(tableName, tableName)
        var section = source
        fun select(name: String) {
            if (name == tableName) section = afterTable else section.select(name, name)
        }
        val original = (if (payload == input) source else ZipSource(input)).entries().values.sortedBy { it.payloadLocation.first }
        val resources = TreeMap<Long, ArrayDeque<Entry>>()
        fun isMovable(entry: Entry) = entry.compressionFlag.toInt() == ZipEntry.DEFLATED && entry.name.startsWith("res/")
        fun header(entry: Entry) = 30L + entry.name.toByteArray(Charsets.UTF_8).size
        fun size(entry: Entry) = header(entry) + (if (entry.name == tableName) table.entries().getValue(tableName) else entry).compressedSize
        for (entry in original.filter(::isMovable)) {
            resources.getOrPut(size(entry)) { ArrayDeque() }.addLast(entry)
        }

        var offset = 0L
        val moved = mutableSetOf<String>()
        fun takeResource(length: Long): Entry {
            val bucket = resources.getValue(length)
            val resource = bucket.removeFirst()
            if (bucket.isEmpty()) resources.remove(length)
            return resource
        }

        for (entry in original) {
            if (moved.remove(entry.name)) continue
            val alignment = when {
                entry.isCompressed -> 1
                entry.name.endsWith(".so") -> 16_384
                else -> 4
            }
            if (isMovable(entry)) {
                check(takeResource(size(entry)) === entry)
            } else if (alignment == 16_384) {
                // Fill the estimated SDK alignment gap using resources already compressed by AGP.
                // SDK Zopfli can change that estimate. zipalign is authoritative for every final offset.
                var gap = Math.floorMod(-offset - header(entry), alignment)
                while (true) {
                    val length = resources.floorKey(gap.toLong()) ?: break
                    val resource = takeResource(length)
                    select(resource.name)
                    moved.add(resource.name)
                    offset += length
                    gap -= length.toInt()
                }
            }
            select(entry.name)
            offset += size(entry) + Math.floorMod(-offset - header(entry), alignment)
        }
        ZipArchive(output).use { archive ->
            archive.setComment(source.comment)
            archive.add(source)
            archive.add(table)
            archive.add(afterTable)
        }
    }

    @TaskAction
    fun compress() {
        // Preserve the relative layout of companion files, including ART profiles.
        files.sync {
            from(inputApks)
            into(outputApks)
            exclude("**/*.apk", "output-metadata.json")
        }
        val labels = translatedLabels()
        val align = zipalign.get().asFile
        var previous: Pair<Path, Path>? = null
        transform.submit(this) { artifact ->
            val input = artifact.path.toFile()
            val relative = input.relativeTo(inputApks.get().asFile)
            val output = outputApks.get().file(relative.path).asFile
            output.parentFile.mkdirs()
            val scratch = Files.createTempDirectory(temporaryDir.toPath(), "delivery-")
            val ordered = scratch.resolve("ordered.apk")
            try {
                val compact = optimizeLabels(input.toPath(), scratch, labels)
                val raw = input.toPath()
                val reused = previous?.let { (previousInput, previousOutput) ->
                    val attempt = scratch.resolve("reuse")
                    try {
                        Files.createDirectory(attempt)
                        if (!matchesPreviousInput(raw, previousInput, attempt)) return@let false
                        val staged = attempt.resolve("ordered.apk")
                        orderResourcesForAlignment(raw, staged, compact, previousOutput)
                        val alignment = processes.exec {
                            commandLine(align, "-P", "16", "4", staged.toFile(), output)
                            isIgnoreExitValue = true
                        }
                        alignment.exitValue == 0 && processes.exec {
                            commandLine(align, "-c", "-P", "16", "4", output)
                            isIgnoreExitValue = true
                        }.exitValue == 0
                    } catch (exception: IOException) {
                        logger.info("Falling back to full APK compression", exception)
                        false
                    } finally {
                        attempt.toFile().deleteRecursively()
                    }
                } == true
                if (!reused) {
                    Files.deleteIfExists(output.toPath())
                    orderResourcesForAlignment(raw, ordered, compact)
                    processes.exec { commandLine(align, "-z", "-P", "16", "4", ordered.toFile(), output) }
                    processes.exec { commandLine(align, "-c", "-P", "16", "4", output) }
                    previous = raw to output.toPath()
                }
            } finally {
                scratch.toFile().deleteRecursively()
            }
            output
        }
    }
}

apply(from = isolated.rootProject.projectDirectory.file("gradle/app-conventions.gradle").asFile)
apply(from = isolated.rootProject.projectDirectory.file("native/android-runtime/package.gradle").asFile)
apply(from = isolated.rootProject.projectDirectory.file("gradle/pii-safe/compiler.gradle").asFile)
extra["emailBundleApk"] = com.android.build.api.artifact.SingleArtifact.APK_FROM_BUNDLE
extra["emailMergedManifest"] = com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST
apply(from = isolated.rootProject.projectDirectory.file("gradle/app-reports.gradle").asFile)
apply(from = isolated.rootProject.projectDirectory.file("gradle/app-quality.gradle").asFile)

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

val generatedFlags = layout.buildDirectory.dir("generated/featureflags")
val featureFlagTools = configurations.create("featureFlagTools") { isCanBeConsumed = false }
val flagGenerator = isolated.rootProject.projectDirectory.file("scripts/GenerateFeatureFlags.java").asFile
val flagCatalog = isolated.rootProject.projectDirectory.file("config/featureflag/email_mobile_featureflag.catalog.json").asFile
val flagSchema = isolated.rootProject.projectDirectory.file("config/featureflag/email_mobile_featureflag.schema.json").asFile
val generateFeatureFlags = tasks.register<JavaExec>("generateFeatureFlags") {
    inputs.files(flagGenerator, flagCatalog, flagSchema)
    outputs.dir(generatedFlags)
    classpath = featureFlagTools
    mainClass.set(flagGenerator.absolutePath)
    args(flagCatalog, flagSchema, generatedFlags.get().asFile)
}

val testCoverageEnabled = providers
    .gradleProperty("testCoverageEnabled")
    .isPresent

// Opt in to code and resource shrinking for the debug app.
val optimizeDebug = providers.gradleProperty("optimizeDebug")
    .map(String::toBooleanStrict)
    .orElse(false)
    .get()

// Build away from the phone without copying its signing key.
val unsignedDebug = providers.gradleProperty("unsignedDebug")
    .map(String::toBooleanStrict)
    .orElse(false)
    .get()

// Upgrade-compatible production APK for the existing installed Email package.
val buildOptimizedDelivery = providers.gradleProperty("buildOptimizedDelivery")
    .map(String::toBooleanStrict)
    .orElse(false)
    .get()

val deliveryArm64 = providers.gradleProperty("deliveryArm64")
    .map(String::toBooleanStrict)
    .orElse(false)
    .get()

require(!deliveryArm64 || buildOptimizedDelivery) {
    "deliveryArm64 requires buildOptimizedDelivery"
}

require(!buildOptimizedDelivery || !(testCoverageEnabled || unsignedDebug || optimizeDebug)) {
    "buildOptimizedDelivery uses its own unsigned release pipeline"
}

require(!optimizeDebug || !testCoverageEnabled) {
    "optimizeDebug cannot be combined with testCoverageEnabled"
}

android {
    lint.checkGeneratedSources = true
    if (deliveryArm64) {
        splits.abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    namespace = "app.smallthings.email.android"
    testOptions.unitTests.isIncludeAndroidResources = true
    buildFeatures.aidl = true
    buildFeatures.resValues = true
    sourceSets.named("main") {
        kotlin.directories += generatedFlags.get().dir("kotlin").asFile.path
        res.directories += generatedFlags.get().dir("res").asFile.path
    }
    sourceSets.named("test") {
        resources.directories += generatedFlags.get().dir("res/raw").asFile.path
    }

    defaultConfig {
        applicationId = "app.smallthings.email"
        buildConfigField("boolean", "FEATURE_DEBUG", "false")
        buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android\"")
        manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android"

        // Pinned fork version. Change only after explicit user instruction.
        // Keep code 4 so existing debug installs can update without losing data.
        versionCode = 4
        versionName = "0.1.0"

        buildConfigField("String", "CLIENT_INFO_APP_NAME", "\"Email\"")
    }

    androidResources {
        // Keep in sync with the resource string array "supported_languages"
        localeFilters += listOf(
            "ar",
            "be",
            "bg",
            "br",
            "ca",
            "co",
            "cs",
            "cy",
            "da",
            "de",
            "el",
            "en",
            "en-rGB",
            "eo",
            "es",
            "et",
            "eu",
            "fa",
            "fi",
            "fr",
            "fy",
            "ga",
            "gd",
            "gl",
            "hr",
            "hu",
            "in",
            "is",
            "it",
            "iw",
            "ja",
            "ko",
            "lt",
            "lv",
            "nb",
            "nl",
            "nn",
            "pl",
            "pt-rBR",
            "pt-rPT",
            "ro",
            "ru",
            "sk",
            "sl",
            "sq",
            "sr",
            "sv",
            "ta-rIN",
            "tr",
            "uk",
            "vi",
            "zh-rCN",
            "zh-rTW",
        )
    }

    buildTypes {
        val minify = providers.gradleProperty("minify")
            .map(String::toBoolean)
            .orElse(true)
        release {
            signingConfig = signingConfigs.findByName("release")

            isMinifyEnabled = minify.get()
            isShrinkResources = minify.get()
            isDebuggable = false

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "optimized-jni.pro",
            )

        }

        create("delivery") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")

            // This name is the installed package identity, not the debugging policy.
            applicationIdSuffix = ".debug"
            buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android.debug\"")
            manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android.debug"

            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = null
        }

        debug {
            buildConfigField("boolean", "FEATURE_DEBUG", "true")
            applicationIdSuffix = ".debug"
            buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android.debug\"")
            manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android.debug"

            enableUnitTestCoverage = testCoverageEnabled
            enableAndroidTestCoverage = testCoverageEnabled

            isMinifyEnabled = optimizeDebug
            isShrinkResources = optimizeDebug
            isDebuggable = true

            if (unsignedDebug) {
                signingConfig = null
            }

            if (optimizeDebug) {
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro",
                )
            }

        }
    }

    sourceSets.named("debug") {
        kotlin.directories += "src/demoBackend/kotlin"
    }

    sourceSets.named("delivery") {
        // Retain the exact existing Email OAuth registrations and launcher/widget overlay.
        // Preserve the backend for existing demo accounts without adding demo discovery.
        kotlin.directories += "src/debug/kotlin/app/smallthings/email/android/auth"
        kotlin.directories += "src/demoBackend/kotlin"
        manifest.srcFile("src/debug/AndroidManifest.xml")
        res.directories += "src/debug/res"
    }

    flavorDimensions += listOf("app")
    productFlavors {
        create("foss") {
            dimension = "app"
            buildConfigField("String", "PRODUCT_FLAVOR_APP", "\"foss\"")
        }

    }

    bundle {
        language {
            // Ship translations together so a system language change also works offline.
            enableSplit = false
        }
    }

    packaging {
        jniLibs {
            excludes += listOf("kotlin/**")
        }

        resources {
            excludes += listOf(
                "META-INF/*.kotlin_module",
                "kotlin/**",
                "DebugProbesKt.bin",
            )
        }
    }
}

androidComponents {
    if (deliveryArm64) {
        onVariants { variant ->
            for (output in variant.outputs) {
                val abi = output.filters.firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
                if (abi != null) {
                    output.enabled.set(variant.buildType == "delivery" && abi.identifier == "arm64-v8a")
                }
            }
        }
    }
    onVariants { variant ->
        variant.resValues.put(
            variant.makeResValueKey("string", "installed_application_id"),
            variant.applicationId.map { ResValue(it) },
        )
        if (variant.isMinifyEnabled && variant.buildType in setOf("release", "delivery")) {
            // The release R8 rule verifies that the native DataStore loader is unused.
            variant.packaging.jniLibs.excludes.add("**/libdatastore_shared_counter.so")
        }
    }
    if (optimizeDebug) {
        onVariants(selector().withBuildType("debug")) { variant ->
            variant.packaging.dex.useLegacyPackaging.set(true)
        }
    }
    onVariants(selector().withBuildType("delivery")) { variant ->
        val executableName = if (System.getProperty("os.name").startsWith("Windows")) "zipalign.exe" else "zipalign"
        val toolPath = "build-tools/${android.buildToolsVersion}/$executableName"
        val alignTool = sdkComponents.sdkDirectory.map { it.file(toolPath) }
        val aaptName = if (System.getProperty("os.name").startsWith("Windows")) "aapt2.exe" else "aapt2"
        val aaptPath = "build-tools/${android.buildToolsVersion}/$aaptName"
        val resourceTool = sdkComponents.sdkDirectory.map { it.file(aaptPath) }
        val compress = tasks.register<CompressDeliveryApks>(variant.computeTaskName("compress", "Apks")) {
            zipalign.set(alignTool)
            aapt2.set(resourceTool)
            appTextResources.from(fileTree("src/main/res/values") { include("*.xml") })
            appTextResources.from(tasks.named("generateMailNativeBindings").map {
                it.outputs.files.singleFile.resolve("res/values/mail_product_english.xml")
            })
            textSymbols.set(layout.buildDirectory.dir("outputs/private-text-symbols/${variant.name}"))
            archiveTools.from(ZipSource::class.java.protectionDomain.codeSource.location.toURI())
        }
        val request = variant.artifacts.use(compress)
            .wiredWithDirectories(CompressDeliveryApks::inputApks, CompressDeliveryApks::outputApks)
            .toTransformMany(SingleArtifact.APK)
        compress.configure {
            transform = request
            // AGP writes its metadata in a final task action, pointing profiles back at the input.
            // This transform retains every output filename, so the packaged metadata is valid verbatim.
            doLast("preserveRelativeDeliveryMetadata") {
                val pack = this as CompressDeliveryApks
                val metadata = "output-metadata.json"
                pack.inputApks.file(metadata).get().asFile.copyTo(pack.outputApks.file(metadata).get().asFile, overwrite = true)
            }
        }

        variant.packaging.dex.useLegacyPackaging.set(true)
        variant.packaging.resources.excludes.addAll(
            "META-INF/*.version",
            // R8 removes Apache's unused PSL loader. OkHttp uses its own packaged list.
            "org/publicsuffix/list/effective_tld_names.dat",
        )
    }
    onVariants(selector().withBuildType("release")) { variant ->
        // Compress standalone release APK code; app-bundle delivery is configured separately.
        variant.packaging.dex.useLegacyPackaging.set(true)
        variant.packaging.resources.excludes.addAll(
            "META-INF/*.version",
            // Apache's unused PSL loader is removed by R8; keep OkHttp's active database.
            "org/publicsuffix/list/effective_tld_names.dat",
        )
    }
}

apply(from = isolated.rootProject.projectDirectory.file("native/mail-renderer/package.gradle").asFile)
apply(from = isolated.rootProject.projectDirectory.file("gradle/app-distribution-inputs.gradle").asFile)

dependencies {
    add(featureFlagTools.name, libs.networknt.jsonSchemaValidator)

    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.10.0")
    implementation(libs.androidx.activity)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation("androidx.emoji2:emoji2:1.4.0")
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.window)
    implementation(libs.androidx.work.runtime)
    implementation(libs.apache.httpclient5)
    implementation(libs.appauth)
    implementation(libs.koin.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.datetime)
    implementation(libs.koin.core)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.commons.io)
    constraints {
        // Glide also consumes ExifInterface. Preserve its selected decoder when FileKit is debug-only.
        implementation("androidx.exifinterface:exifinterface:1.4.2")
    }
    debugImplementation(libs.filekit.core)
    implementation(libs.glide)
    implementation(libs.jetbrains.annotations)
    implementation(libs.jsoup)
    implementation(libs.koin.core.viewmodel)
    implementation(libs.kotlinx.io.core)
    implementation(libs.mime4j.core)
    implementation(libs.mime4j.dom)
    implementation(libs.minidns.hla)
    implementation(libs.moshi)
    implementation(libs.okhttp)
    implementation(libs.okio)
    implementation(libs.safeContentResolver)
    debugImplementation(libs.tb.mobile.components.core.logging.file)
    implementation(libs.uri)

    testImplementation(libs.androidx.webkit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.koin.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.forkhandles.fabrikate4k)
    testImplementation(libs.icu4j.charset)
    testImplementation(libs.jdom2)
    testImplementation(libs.junit)
    testImplementation(libs.jutf7)
    testImplementation(libs.jzlib)
    testImplementation(libs.kotlin.reflect)
    testImplementation(libs.kxml2)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.forkhandles.bom))

    compileOnly(libs.xmlpull)

    annotationProcessor(libs.glide.compiler)
}

dependencyGuard {
    configuration("fossReleaseRuntimeClasspath")
}

tasks.register("printConfigurations") {
    doLast {
        configurations.forEach { configuration ->
            println("Configuration: ${configuration.name}")
            configuration.dependencies.forEach { dependency ->
                println("  - ${dependency.group}:${dependency.name}:${dependency.version}")
            }
        }
    }
}


// NavigationEvent only uses binary-retained annotations from these modules.
androidComponents {
    onVariants(selector().all()) { variant ->
        configurations.matching { it.name == "${variant.name}RuntimeClasspath" }.configureEach {
            exclude(group = "androidx.compose.runtime", module = "runtime-annotation")
            exclude(group = "androidx.compose.runtime", module = "runtime-annotation-android")
        }
    }
}

android {
    for (type in buildTypes.names) {
        sourceSets.named(type) {
            kotlin.directories += if (type == "debug") "src/featureDebug/kotlin" else "src/featureRelease/kotlin"
            if (type == "debug" || type == "delivery") {
                kotlin.directories += "src/demoMail/kotlin"
                resources.directories += "src/demoMail/resources"
            }
        }
        if (type == "debug" || type == "delivery") {
            dependencies.add("${type}Implementation", libs.kotlinx.serialization.json)
        }
    }
}

tasks.named("preBuild") { dependsOn(generateFeatureFlags) }
tasks.matching { it.name.endsWith("UnitTestJavaRes") }.configureEach { dependsOn(generateFeatureFlags) }

androidComponents {
    beforeVariants(selector().withBuildType("delivery")) { builder ->
        builder.enable = buildOptimizedDelivery
        if (buildOptimizedDelivery) {
            checkNotNull(builder.hostTests["UnitTest"]).enable = true
        }
    }
}

dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit.ktx)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.assertk)
}
