import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.android.application) }

val abis = when {
    providers.gradleProperty("debugArm64").orNull == "true" ||
        providers.gradleProperty("deliveryArm64").orNull == "true" -> listOf("arm64-v8a")
    else -> listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
}
abstract class RustBuild : Exec() {
    @get:OutputDirectory abstract val libraries: DirectoryProperty
}
val unsigned = providers.gradleProperty("unsignedDebug").orNull == "true"
val optimize = providers.gradleProperty("optimizeDebug").orNull == "true"
android {
    namespace = "app.smallthings.email.android"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "app.smallthings.email"
        minSdk = 28
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.0"
        ndk.abiFilters.addAll(abis)
    }
    flavorDimensions += "app"
    productFlavors { create("foss") { dimension = "app" } }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            if (unsigned) signingConfig = null
            isMinifyEnabled = optimize
            isShrinkResources = optimize
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
        }
        create("delivery") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            matchingFallbacks += "release"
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

dependencies {
    implementation(project(":kotlin-ui"))
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0")
}
