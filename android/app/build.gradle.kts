import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins { alias(libs.plugins.android.application) }

val abis = when {
    providers.gradleProperty("debugArm64").orNull == "true" ||
        providers.gradleProperty("arm64").orNull == "true" -> listOf("arm64-v8a")
    else -> listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
}
abstract class RustBuild : Exec() {
    @get:OutputDirectory abstract val libraries: DirectoryProperty
}
val visualTest = providers.gradleProperty("visualTest").orNull == "true"
val unsigned = providers.gradleProperty("unsignedDebug").orNull == "true"
val optimize = providers.gradleProperty("optimizeDebug").orNull == "true"
val mailUi = isolated.rootProject.projectDirectory.dir("kotlin-ui/applications/email/client").asFile
apply(from = "../release-signing.gradle")

android {
    sourceSets["main"].apply {
        kotlin.directories.add(mailUi.resolve("kotlin").path)
        res.directories.add(mailUi.resolve("res").path)
    }
    namespace = "app.smallthingz.bettermail"
    testOptions.unitTests.isIncludeAndroidResources = true
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "app.itsmesamey.mymail"
        minSdk = 28
        targetSdk = 37
        versionCode = 17
        versionName = "0.1.0"
        // This runner belongs only to the separate explicit owned fixture APK.
        testInstrumentationRunner = "app.smallthingz.bettermail.MyMailMode11Instrumentation"
        ndk.abiFilters.addAll(abis)
    }
    flavorDimensions += "app"
    productFlavors { create("foss") { dimension = "app" } }
    buildTypes {
        debug {
            applicationIdSuffix = if (visualTest) ".visual.alpha" else ".debug"
            if (unsigned) signingConfig = null
            isMinifyEnabled = optimize
            isShrinkResources = optimize
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
        }
        configureEach { proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.jniLibs.useLegacyPackaging = true
}
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }

val root = isolated.rootProject.projectDirectory.dir("..")
androidComponents.onVariants { variant ->
    val rust = tasks.register<RustBuild>("buildRust" + variant.name.replaceFirstChar { it.uppercase() }) {
        workingDir(root.asFile)
        inputs.files(fileTree(root.asFile) {
            include("Cargo.*", "crates/**")
            exclude("**/target/**", "**/.git/**")
        })
        inputs.property("abis", abis)
        val targets = abis
        args("ndk", *abis.flatMap { listOf("-t", it) }.toTypedArray(), "--platform", "28")
        executable = "cargo"
        doFirst {
            val out = (this as RustBuild).libraries.get().asFile
            out.listFiles()?.filter { it.name !in targets }?.forEach { it.deleteRecursively() }
            args("-o", out.absolutePath, "build", "--locked", "--release", "--lib", "-p", "mail-client")
        }
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(rust, RustBuild::libraries)
}

// One independently qualified shared Android API; no duplicate native
// provider library bundled into MyMail. Exact artifact pin, not fallback.
val mysyncAarPath = providers.gradleProperty("mysyncClientAar").orNull
    ?: error("Supply the qualified MySync Android client with -PmysyncClientAar=<path>")
val mysyncAar = file(mysyncAarPath)
check(mysyncAar.isFile) { "Qualified MySync Android client artifact is missing" }
val mysyncExpectedSha = providers.gradleProperty("mysyncClientAarSha256").orNull
    ?: error("Supply the exact qualified MySync client SHA-256")
check(mysyncExpectedSha == "1eae643f9b98e828d4c9c848461d114b45a0154ffb92d026926cf02fba7b8d1e") { "MySync Android client qualification pin changed" }
val mysyncDigest = MessageDigest.getInstance("SHA-256")
mysyncAar.inputStream().use { input ->
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        mysyncDigest.update(buffer,0,read)
    }
}
val mysyncSha = mysyncDigest.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
check(mysyncSha == mysyncExpectedSha) { "MySync Android client artifact does not match the qualified release" }

dependencies {
    implementation(files(mysyncAar))
    implementation(project(":kotlin-ui"))
    implementation(project(":control"))
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}

// Run on every variant, including direct assemble invocations that skip Android lint.
val checkKotlinUi = tasks.register("checkKotlinUi") {
    group = "verification"
    val sources = fileTree("src") {
        include("**/*.kt", "**/*.java", "**/res/layout*/**/*.xml")
        exclude("test*/**", "androidTest/**")
    }
    val presentation = fileTree(mailUi) { include("**/*.kt", "**/*.java", "**/res/layout*/**/*.xml") }
    inputs.files(sources, presentation)
    doLast {
        val generic = Regex("""\b(?:MaterialAlertDialogBuilder|AlertDialog|BottomSheetDialog(?:Fragment)?|DialogFragment|Toast|Snackbar|PopupMenu|PopupWindow|ProgressDialog|android\.R\.layout|androidx\.compose)\b|\b(?:Dialog|Button|ImageButton|TextView|EditText|CheckBox|RadioButton|Switch|Spinner|ProgressBar|SeekBar|SwitchCompat|FloatingActionButton|MaterialButton|TextInputLayout|TextInputEditText|MaterialSwitch)\s*\(""")
        val faults = mutableListOf<String>()
        for (source in sources + presentation) {
            if (source in sources && source.readText().contains(Regex("""(?m)^import (android\.(view|widget)|smallthingz\.ui|androidx\.appcompat)\."""))) {
                faults.add("${source.name} belongs in kotlin-ui/applications/email/client")
            }
            if (source.extension == "xml") faults.add("${source.name} uses an XML layout")
            else source.readLines().forEachIndexed { i, line ->
                if (!line.trimStart().startsWith("//")) generic.find(line)?.let {
                    faults.add("${source.name}:${i + 1} uses ${it.value}")
                }
            }
        }
        check(faults.isEmpty()) {
            "Unthemed UI is forbidden. Use SmallThingz/kotlin-ui.\n" + faults.joinToString("\n")
        }
    }
}
tasks.matching { it.name in setOf("preBuild", "check", "lint") }.configureEach {
    dependsOn(checkKotlinUi)
}
