plugins {
    id(EmailPlugins.App.android)
    alias(libs.plugins.dependency.guard)
    alias(libs.plugins.tb.app.badging)
    alias(libs.plugins.tb.app.versioning)
}

val testCoverageEnabled = providers
    .gradleProperty("testCoverageEnabled")
    .isPresent

// Opt-in for a smaller existing debug app; normal debug and visual builds stay unminified.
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

require(!buildOptimizedDelivery || !(testCoverageEnabled || unsignedDebug || optimizeDebug)) {
    "buildOptimizedDelivery uses its own unsigned release pipeline"
}

require(!optimizeDebug || !testCoverageEnabled) {
    "optimizeDebug cannot be combined with testCoverageEnabled"
}

android {
    namespace = "app.smallthings.email.android"

    defaultConfig {
        applicationId = "app.smallthings.email"
        buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android\"")
        manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android"
        testApplicationId = "app.smallthings.email.tests"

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

    signingConfigs {
        val useUploadKey = providers.gradleProperty("tb.useUploadKey")
            .map(String::toBoolean)
            .orElse(true)
            .get()

        createSigningConfig(project, SigningType.TB_RELEASE, isUpload = useUploadKey)
        createSigningConfig(project, SigningType.TB_BETA, isUpload = useUploadKey)
        createSigningConfig(project, SigningType.TB_DAILY, isUpload = useUploadKey)
    }

    buildTypes {
        val minify = providers.gradleProperty("minify")
            .map(String::toBoolean)
            .orElse(true)
        release {
            signingConfig = signingConfigs.getByType(SigningType.TB_RELEASE)

            isMinifyEnabled = minify.get()
            isShrinkResources = minify.get()
            isDebuggable = false

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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

        create("beta") {
            initWith(getByName("release"))

            signingConfig = signingConfigs.getByType(SigningType.TB_BETA)

            applicationIdSuffix = ".beta"
            buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android.beta\"")
            manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android.beta"

            isMinifyEnabled = minify.get()
            isShrinkResources = minify.get()
            isDebuggable = false

            matchingFallbacks += listOf("release")

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )

        }

        create("daily") {
            initWith(getByName("release"))

            signingConfig = signingConfigs.getByType(SigningType.TB_DAILY)

            applicationIdSuffix = ".daily"
            buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android.daily\"")
            manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android.daily"

            isMinifyEnabled = minify.get()
            isShrinkResources = minify.get()
            isDebuggable = false

            matchingFallbacks += listOf("release")

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )

        }

        debug {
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

        create("full") {
            dimension = "app"
            buildConfigField("String", "PRODUCT_FLAVOR_APP", "\"full\"")
        }
    }

    bundle {
        language {
            // Don't split by language. Otherwise our in-app language switcher won't work.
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
    if (optimizeDebug) {
        onVariants(selector().withBuildType("debug")) { variant ->
            variant.packaging.dex.useLegacyPackaging.set(true)
        }
    }
    onVariants(selector().withBuildType("delivery")) { variant ->
        variant.packaging.dex.useLegacyPackaging.set(true)
        // R8 removes Apache's unused PSL loader. OkHttp uses its own packaged list.
        variant.packaging.resources.excludes.add("org/publicsuffix/list/effective_tld_names.dat")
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

dependencies {
    implementation(projects.appCommon)
    implementation(project(":native-ui"))
    implementation(projects.core.ui.legacy.theme2.email)
    implementation(projects.feature.launcher)

    implementation(projects.legacy.core)
    implementation(projects.legacy.ui.legacy)

    implementation(projects.core.featureflag)

    implementation(projects.feature.account.settings.impl)
    implementation(projects.feature.mcp.impl)
    implementation(projects.feature.mail.message.list.api)
    implementation(projects.feature.mail.message.list.internal)
    implementation(projects.feature.mail.message.reader.api)

    implementation(projects.feature.widget.messageList)
    implementation(projects.feature.widget.messageListNative)
    implementation(projects.feature.widget.shortcut)
    implementation(projects.feature.widget.unread)


    implementation(libs.androidx.work.runtime)

    implementation(projects.feature.autodiscovery.api)
    debugImplementation(projects.backend.demo)
    "deliveryImplementation"(projects.backend.demo)
    "dailyImplementation"(projects.backend.demo)
    debugImplementation(projects.feature.autodiscovery.demo)
    "dailyImplementation"(projects.feature.autodiscovery.demo)


    implementation(projects.feature.migration.qrcode)
    implementation(projects.feature.settings.import)

    // TODO remove once OAuth ids have been moved from TBD to TBA
    releaseImplementation(libs.appauth)
    "deliveryImplementation"(libs.appauth)

    // Required for DependencyInjectionTest
    testImplementation(projects.core.ui.native.common)
    testImplementation(projects.feature.account.api)
    testImplementation(projects.feature.account.common)
    testImplementation(projects.plugins.openpgpApiLib.openpgpApi)

    testImplementation(libs.appauth)
    "testDeliveryImplementation"(libs.mockito.kotlin)

}

dependencyGuard {
    configuration("fossDailyRuntimeClasspath")
    configuration("fossBetaRuntimeClasspath")
    configuration("fossReleaseRuntimeClasspath")

    configuration("fullDailyRuntimeClasspath")
    configuration("fullBetaRuntimeClasspath")
    configuration("fullReleaseRuntimeClasspath")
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

codeCoverage {
    branchCoverage = 0
    lineCoverage = 25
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

// This opt-in is only for the isolated visual fixtures and their companion.
val optimizeVisual = providers.gradleProperty("optimizeVisual")
    .map(String::toBooleanStrict)
    .orElse(false)
    .get()
// A distinct, explicitly named QA install preserves test apps signed by other owners.
val visualQaSuffix = providers.gradleProperty("visualQaSuffix").orElse("").get()
require(visualQaSuffix.isEmpty() || visualQaSuffix.matches(Regex("[a-z][a-z0-9]{0,23}"))) {
    "visualQaSuffix must be an alphanumeric QA label starting with a lowercase letter"
}
val visualPackageSuffix = ".visual" + visualQaSuffix.takeIf(String::isNotEmpty)?.let { ".$it" }.orEmpty()
require(!optimizeVisual || !(testCoverageEnabled || unsignedDebug || optimizeDebug)) {
    "optimizeVisual requires isolated signing and cannot be combined with coverage or debug optimization"
}

// A separate process invocation selects a single instrumentation target in AGP.
val releaseReaderCohort = providers.gradleProperty("releaseReaderCohort")
    .map(String::toBooleanStrict).orElse(false).get()
require(!releaseReaderCohort || !(optimizeVisual || optimizeDebug || unsignedDebug || testCoverageEnabled ||
    buildOptimizedDelivery || visualQaSuffix.isNotEmpty())) {
    "The release reader cohort owns its exact isolated package and build graph"
}
val readerPerfArm = providers.gradleProperty("readerPerfArm").orNull
require(if (releaseReaderCohort) readerPerfArm in setOf("c194baseline", "c194candidate") else readerPerfArm == null)
val readerPerfSuffix = ".visual.perf.$readerPerfArm"
val fixtureBuildType = if (releaseReaderCohort) "benchmarkDelivery" else "visual"

// Ordinary launcher QA is a separately opted-in local APK, independent of instrumentation.
val readerUiQa = providers.gradleProperty("readerUiQa").map(String::toBooleanStrict).orElse(false).get()
val readerUiQaC198 = providers.gradleProperty("readerUiQaC198").map(String::toBooleanStrict).orElse(false).get()
val readerUiQaValidation832e = providers.gradleProperty("readerUiQaValidation832e")
    .map(String::toBooleanStrict).orElse(false).get()
require(!readerUiQaC198 || readerUiQa) { "readerUiQaC198 requires readerUiQa" }
require(!readerUiQaValidation832e || (readerUiQa && !readerUiQaC198)) {
    "readerUiQaValidation832e requires readerUiQa and cannot be combined with readerUiQaC198"
}
require(!readerUiQa || !(releaseReaderCohort || buildOptimizedDelivery || optimizeVisual || optimizeDebug ||
    unsignedDebug || testCoverageEnabled || visualQaSuffix.isNotEmpty())) {
    "readerUiQa is an independent Foss-only QA build"
}

// Instrumentation has a separate UID, storage and APK. Personal debug is never a test target.
android {
    testBuildType = fixtureBuildType
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testApplicationId = if (releaseReaderCohort) "app.smallthings.email$readerPerfSuffix.tests"
            else "app.smallthings.email$visualPackageSuffix.tests"
        if (releaseReaderCohort) {
            testInstrumentationRunner = "app.smallthings.email.visual.ReleaseReaderRunner"
        }
    }
    buildTypes.create("visual") {
        initWith(buildTypes.getByName("debug"))
        isMinifyEnabled = optimizeVisual
        isShrinkResources = optimizeVisual
        if (optimizeVisual) {
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "proguard-visual-fixture-abi.pro",
            )
            testProguardFiles("proguard-visual-tests.pro")
        }
        applicationIdSuffix = visualPackageSuffix
        matchingFallbacks += listOf("debug")
        manifestPlaceholders["oauthRedirectScheme"] = "app.smallthings.email$visualPackageSuffix.disabled"
    }
    if (readerUiQa) {
        buildTypes.create("readerUiQa") {
            initWith(buildTypes.getByName("debug"))
            matchingFallbacks += "release"
            val qaSuffix = when {
                readerUiQaValidation832e -> ".readerqa.validation832e"
                readerUiQaC198 -> ".readerqa.c198"
                else -> ".readerqa"
            }
            val qaPackage = "app.smallthings.email$qaSuffix"
            applicationIdSuffix = qaSuffix
            buildConfigField("String", "READER_QA_PACKAGE", "\"$qaPackage\"")
            buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"$qaPackage.disabled\"")
            manifestPlaceholders["oauthRedirectScheme"] = "$qaPackage.disabled"
            isDebuggable = true
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = null
        }
    }
    if (releaseReaderCohort) {
        buildTypes.create("benchmarkDelivery") {
            initWith(buildTypes.getByName("release"))
            matchingFallbacks += "release"
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = readerPerfSuffix
            buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"app.smallthings.email$readerPerfSuffix.disabled\"")
            manifestPlaceholders["oauthRedirectScheme"] = "app.smallthings.email$readerPerfSuffix.disabled"
            proguardFile("proguard-benchmark-reader-callback.pro")
            testProguardFiles("proguard-benchmark-reader-runner.pro")
        }
        // Only the SDK bridge callers belong in this companion. Keep the offline test manifest.
        sourceSets.named("androidTest") {
            setRoot("src/releaseReaderRunner")
            manifest.srcFile("src/androidTest/AndroidManifest.xml")
        }
        sourceSets.maybeCreate("androidTestBenchmarkDelivery").setRoot("src/releaseReaderRunnerVariant")
        sourceSets.named("benchmarkDelivery") {
            manifest.srcFile("src/visual/AndroidManifest.xml")
            // Reuse the original delivery Koin module, including its offline backend and absence of debug overrides.
            kotlin.directories += listOf(
                "src/delivery/kotlin",
                "src/demoBackend/kotlin",
                "src/visual/kotlin/app/smallthings/email/android/auth",
                "src/visual/kotlin/app/smallthings/email/visual",
            )
        }
    }
}
androidComponents {
    if (optimizeVisual) {
        onVariants(selector().withBuildType("visual")) { variant ->
            variant.packaging.dex.useLegacyPackaging.set(true)
        }
    }
    if (releaseReaderCohort) {
        onVariants(selector().withBuildType("benchmarkDelivery")) { variant ->
            variant.packaging.dex.useLegacyPackaging.set(true)
            variant.packaging.resources.excludes.add("org/publicsuffix/list/effective_tld_names.dat")
        }
    }
    beforeVariants(selector().all()) { builder ->
        val isFoss = builder.productFlavors.any { it.first == "app" && it.second == "foss" }
        val isolated = builder.buildType == fixtureBuildType && isFoss
        val delivery = builder.buildType == "delivery" && buildOptimizedDelivery && isFoss
        if (builder.buildType in setOf("visual", "benchmarkDelivery") && !isolated) builder.enable = false
        if (builder.buildType == "delivery" && !delivery) builder.enable = false
        if (builder.buildType == "readerUiQa" && !isFoss) builder.enable = false
        builder.enableAndroidTest = isolated
        // The visual device-test build type overrides AGP's default host test selection.
        if (builder.buildType == "debug" || delivery) {
            checkNotNull(builder.hostTests["UnitTest"]) {
                "The ${builder.buildType} variant must provide its JVM UnitTest component"
            }.enable = true
        }
    }
}
// initWith copies build-type options, not dependency configurations.
listOf("Implementation", "RuntimeOnly", "CompileOnly").forEach { suffix ->
    configurations.named("visual$suffix") {
        extendsFrom(configurations.getByName("debug$suffix"))
    }
}
dependencies {
    if (readerUiQa) {
        "readerUiQaImplementation"(projects.backend.demo)
        "readerUiQaImplementation"(projects.core.preference.api)
        "readerUiQaImplementation"(projects.core.ui.native.common)
        "readerUiQaImplementation"(projects.feature.account.api)
        "readerUiQaImplementation"(projects.feature.account.storage.api)
        "readerUiQaImplementation"(projects.legacy.ui.base)
        "readerUiQaImplementation"(libs.androidx.appcompat)
        "readerUiQaImplementation"(libs.androidx.core.ktx)
        "readerUiQaImplementation"(libs.androidx.lifecycle.runtime.ktx)
        "readerUiQaImplementation"(libs.koin.core)
        "readerUiQaImplementation"(libs.kotlinx.coroutines.core)
    }
    if (releaseReaderCohort) {
        "benchmarkDeliveryImplementation"(projects.backend.demo)
        "benchmarkDeliveryImplementation"(libs.appauth)
        "benchmarkDeliveryImplementation"(project(":legacy:ui:base"))
        "benchmarkDeliveryImplementation"(libs.androidx.appcompat)
        "benchmarkDeliveryImplementation"(project(":core:ui:theme:api"))
        "benchmarkDeliveryImplementation"(libs.koin.core)
        "benchmarkDeliveryImplementation"(project(":backend:api"))
        "benchmarkDeliveryImplementation"(project(":core:android:account"))
        "benchmarkDeliveryImplementation"(project(":feature:account:api"))
        "benchmarkDeliveryImplementation"(project(":feature:account:storage:api"))
        "benchmarkDeliveryImplementation"(project(":feature:search:impl-legacy"))
        "benchmarkDeliveryImplementation"(project(":mail:common"))
        "benchmarkDeliveryImplementation"(libs.androidx.core.ktx)
        "benchmarkDeliveryImplementation"(libs.androidx.recyclerview)
        "benchmarkDeliveryImplementation"(libs.kotlinx.coroutines.core)
        "benchmarkDeliveryRuntimeOnly"("androidx.concurrent:concurrent-futures-ktx:1.2.0")
    }
    "visualImplementation"(project(":legacy:ui:base"))
    "visualImplementation"(libs.androidx.appcompat)
    "visualImplementation"(project(":core:ui:theme:api"))
    "visualImplementation"(libs.koin.core)
    // AndroidX Test Core uses the 1.2 screenshot adapter from the shared target runtime.
    "visualRuntimeOnly"("androidx.concurrent:concurrent-futures-ktx:1.2.0")
    if (releaseReaderCohort) {
        androidTestImplementation(libs.androidx.test.runner)
        androidTestImplementation(libs.junit)
        return@dependencies
    }
    androidTestImplementation(project(":app-common"))
    androidTestImplementation(project(":backend:api"))
    androidTestImplementation(project(":backend:demo"))
    androidTestImplementation(project(":core:featureflag"))
    androidTestImplementation(project(":feature:search:impl-legacy"))
    androidTestImplementation(project(":core:android:account"))
    androidTestImplementation(project(":core:common"))
    androidTestImplementation(project(":core:validation"))
    androidTestImplementation(project(":core:preference:api"))
    androidTestImplementation(project(":core:ui:contract"))
    androidTestImplementation(project(":core:ui:navigation"))
    androidTestImplementation(project(":core:ui:theme:api"))
    androidTestImplementation(project(":core:ui:theme:manager"))
    androidTestImplementation(project(":feature:account:api"))
    androidTestImplementation(project(":feature:account:common"))
    androidTestImplementation(project(":feature:account:setup"))
    androidTestImplementation(project(":feature:account:server:settings"))
    androidTestImplementation(project(":feature:account:server:certificate"))
    androidTestImplementation(project(":feature:settings:import"))
    androidTestImplementation(libs.okio)
    androidTestImplementation(project(":feature:account:oauth"))
    androidTestImplementation(project(":feature:onboarding:permissions"))
    androidTestImplementation(project(":feature:mail:message:list:api"))
    androidTestImplementation(project(":feature:mail:message:list:internal"))
    androidTestImplementation(project(":feature:mail:message:reader:api"))
    androidTestImplementation(project(":feature:mail:message:reader:impl"))
    androidTestImplementation(project(":feature:notification:api"))
    androidTestImplementation(project(":legacy:ui:legacy"))
    androidTestImplementation(project(":library:token-auto-complete"))
    androidTestImplementation(project(":legacy:core"))
    androidTestImplementation(project(":mail:common"))
    androidTestImplementation(project(":core:android:common"))
    androidTestImplementation(project(":core:android:webkit"))
    androidTestImplementation(project(":feature:account:storage:api"))
    androidTestImplementation(project(":core:ui:native:common"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit.ktx)
    androidTestImplementation(libs.androidx.fragment)
    androidTestImplementation(libs.androidx.preference)
    androidTestImplementation(libs.androidx.core.ktx)
    androidTestImplementation(libs.androidx.recyclerview)
    androidTestImplementation(libs.fastadapter.extensions.drag)
    androidTestImplementation("androidx.drawerlayout:drawerlayout:1.1.1")
    androidTestImplementation(platform(libs.koin.bom))
    androidTestImplementation(libs.koin.core)
    androidTestImplementation(libs.kotlinx.coroutines.core)
    androidTestImplementation(libs.kotlinx.collections.immutable)
    androidTestImplementation(libs.kotlinx.datetime)
    androidTestImplementation(libs.tb.mobile.components.core.logging.core)

}
