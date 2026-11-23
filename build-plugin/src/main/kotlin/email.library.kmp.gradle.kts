import app.smallthings.email.gradle.plugin.ProjectConfig

plugins {
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("app.smallthings.email.gradle.plugin.quality.coverage")
    id("app.smallthings.email.gradle.plugin.quality.detekt")
    id("app.smallthings.email.gradle.plugin.quality.spotless")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    android {
        compileSdk = ProjectConfig.Android.sdkCompile
        minSdk = ProjectConfig.Android.sdkMin

        withHostTest {
            isIncludeAndroidResources = true
        }

        compilerOptions {
            jvmTarget.set(ProjectConfig.Compiler.jvmTarget)
        }
    }

    jvm {
        compilerOptions {
            jvmTarget.set(ProjectConfig.Compiler.jvmTarget)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project.dependencies.platform(libs.kotlin.bom))
            implementation(project.dependencies.platform(libs.koin.bom))
            implementation(project.dependencies.platform(libs.tb.mobile.components.bom))

            implementation(libs.bundles.shared.kmp.common)
            implementation(libs.bundles.shared.tmc.components)
        }

        commonTest.dependencies {
            implementation(libs.bundles.shared.kmp.common.test)
            implementation(libs.bundles.shared.tmc.components.test)
        }

        androidMain.dependencies {
            implementation(libs.bundles.shared.kmp.android)
        }

        androidHostTest.dependencies {
            implementation(libs.bundles.shared.kmp.android.test)
        }

        jvmMain.dependencies {
            implementation(libs.bundles.shared.kmp.jvm)
        }

        jvmTest.dependencies {
            implementation(libs.bundles.shared.kmp.jvm.test)
        }
    }
}

configureKotlinJavaCompatibility()

tasks.withType<Test>().configureEach {
    jvmArgs(ProjectConfig.Testing.robolectricJvmArgs)
}

tasks.register("testsOnCi") {
    dependsOn(
        tasks.withType<Test>(),
    )
}
