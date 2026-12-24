import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.FilterConfiguration
import com.android.build.api.variant.ResValue
import javax.inject.Inject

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

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val nativeResourceKeep: RegularFileProperty

    @get:OutputDirectory
    abstract val textSymbols: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val producerManifest: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val producerSources: ConfigurableFileCollection

    @get:Input
    abstract val offline: Property<Boolean>

    @get:LocalState
    abstract val producerTarget: DirectoryProperty

    @get:OutputDirectory
    abstract val outputApks: DirectoryProperty

    @get:Internal
    lateinit var transform: ArtifactTransformationRequest<CompressDeliveryApks>

    @get:Inject
    abstract val processes: ExecOperations

    @TaskAction
    fun compress() {
        val input = inputApks.get().asFile
        val output = outputApks.get().asFile
        val artifacts = mutableListOf<String>()
        // Pinned AGP visits elements synchronously and records paths without
        // requiring output bytes. Its final action writes transformed metadata.
        transform.submit(this) { artifact ->
            val relative = artifact.path.toFile().relativeTo(input)
            artifacts += relative.invariantSeparatorsPath
            output.resolve(relative.path)
        }
        val request = temporaryDir.resolve("delivery-request.json")
        request.writeText(groovy.json.JsonOutput.toJson(mapOf(
            "input_root" to input.absolutePath,
            "output_root" to output.absolutePath,
            "temp_root" to temporaryDir.resolve("work").absolutePath,
            "text_symbols" to textSymbols.get().asFile.absolutePath,
            "text_resources" to appTextResources.files.map { it.absolutePath },
            "keep" to nativeResourceKeep.get().asFile.absolutePath,
            "aapt2" to aapt2.get().asFile.absolutePath,
            "zipalign" to zipalign.get().asFile.absolutePath,
            "artifacts" to artifacts,
        )), Charsets.UTF_8)
        val manifest = producerManifest.get().asFile
        val command = mutableListOf<Any>("cargo", "run", "--locked", "--manifest-path", manifest,
            "--target-dir", producerTarget.get().asFile)
        if (offline.get()) command += "--offline"
        command.addAll(listOf("--", "compress-delivery-apks", "--request", request))
        processes.exec {
            workingDir(manifest.parentFile.parentFile.parentFile)
            commandLine(command)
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

val generatedFlags = layout.buildDirectory.dir("generated/featureflags-baseline-v1")
apply(from = isolated.rootProject.projectDirectory.file("gradle/featureflags.gradle").asFile)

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

val debugArm64 = providers.gradleProperty("debugArm64").map(String::toBooleanStrict).orElse(false).get()
val deliveryArm64 = providers.gradleProperty("deliveryArm64")
    .map(String::toBooleanStrict)
    .orElse(false)
    .get()

require(!debugArm64 || !buildOptimizedDelivery) { "debugArm64 is only for debug builds" }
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
    compileSdk = 37
    buildToolsVersion = "37.0.0"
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
    }

    defaultConfig {
        minSdk = 28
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
            if (debugArm64) ndk.abiFilters.add("arm64-v8a")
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
            nativeResourceKeep.set(layout.projectDirectory.file("src/main/res/raw/app_smallthings_email_native_routes_keep.xml"))
            textSymbols.set(layout.buildDirectory.dir("outputs/private-text-symbols/${variant.name}"))
            val tools = isolated.rootProject.projectDirectory.dir("scripts/mail-tools")
            producerManifest.set(tools.file("Cargo.toml"))
            producerSources.from(fileTree(tools) { include("Cargo.toml", "Cargo.lock", "src/**") })
            producerTarget.set(layout.buildDirectory.dir("intermediates/mail-delivery-producer/${variant.name}/cargo"))
            offline.set(gradle.startParameter.isOffline)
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

apply(from = isolated.rootProject.projectDirectory.file("gradle/app-distribution-inputs.gradle").asFile)

dependencies {
    implementation(project(":kotlin-ui"))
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
