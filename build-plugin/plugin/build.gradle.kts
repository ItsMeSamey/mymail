import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
    alias(libs.plugins.kotlin.serialization)
}

group = "app.smallthings.email.gradle.plugin"

// Configure the build-logic plugins to target JDK 21 similar to the JDK used to build the project.
java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

dependencies {
    implementation(files(libs.javaClass.superclass.protectionDomain.codeSource.location))

    compileOnly(plugin(libs.plugins.android.application))

    compileOnly(plugin(libs.plugins.kotlin.multiplatform))
    compileOnly(plugin(libs.plugins.kotlin.serialization))



    implementation(plugin(libs.plugins.dependency.check))
    implementation(plugin(libs.plugins.detekt))
    implementation(plugin(libs.plugins.spotless))
    implementation(plugin(libs.plugins.buildconfig))

    compileOnly(plugin(libs.plugins.kover))
    implementation(libs.diff.utils)
    compileOnly(libs.kotlinx.datetime)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.networknt.jsonSchemaValidator)
    implementation(libs.kotlinpoet)
    compileOnly(libs.kotlin.gradle.plugin.api)

    implementation(plugin(libs.plugins.androidx.baselineprofile))

    testImplementation(gradleTestKit())
    testImplementation(libs.junit)
    testImplementation(libs.assertk)
}

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

tasks {
    validatePlugins {
        enableStricterValidation = true
        failOnWarning = true
    }
}

gradlePlugin {
    plugins {
        register("Badging") {
            id = "app.smallthings.email.gradle.plugin.app.badging"
            implementationClass = "app.smallthings.email.gradle.plugin.app.badging.BadgingPlugin"
        }
        register("Versioning") {
            id = "app.smallthings.email.gradle.plugin.app.versioning"
            implementationClass = "app.smallthings.email.gradle.plugin.app.versioning.VersioningPlugin"
        }

        register("QualityCodeCoverage") {
            id = "app.smallthings.email.gradle.plugin.quality.coverage"
            implementationClass = "app.smallthings.email.gradle.plugin.quality.coverage.CodeCoveragePlugin"
        }
        register("QualityDetekt") {
            id = "app.smallthings.email.gradle.plugin.quality.detekt"
            implementationClass = "app.smallthings.email.gradle.plugin.quality.detekt.DetektPlugin"
        }
        register("QualitySpotless") {
            id = "app.smallthings.email.gradle.plugin.quality.spotless"
            implementationClass = "app.smallthings.email.gradle.plugin.quality.spotless.SpotlessPlugin"
        }
        register("FeatureFlagRoot") {
            id = "app.smallthings.email.gradle.plugin.featureflag.root"
            implementationClass = "app.smallthings.email.gradle.plugin.featureflag.FeatureFlagRootPlugin"
        }
        register("FeatureFlagLibrary") {
            id = "app.smallthings.email.gradle.plugin.featureflag.library"
            implementationClass = "app.smallthings.email.gradle.plugin.featureflag.FeatureFlagLibraryPlugin"
        }
        register("PiiSafe") {
            id = "app.smallthings.email.piisafe"
            implementationClass = "app.smallthings.email.gradle.plugin.piisafe.PiiSafeGradleSubplugin"
        }
        register("BaselineProfileProducerAppPlugin") {
            id = "app.smallthings.email.baselineprofile.producer.app"
            implementationClass = "app.smallthings.email.gradle.plugin.app.baselineprofile.BaselineProfileProducerAppPlugin"
        }
        register("BaselineProfileConsumerAppPlugin") {
            id = "app.smallthings.email.baselineprofile.consumer.app"
            implementationClass = "app.smallthings.email.gradle.plugin.app.baselineprofile.BaselineProfileConsumerAppPlugin"
        }
    }
}

private fun plugin(provider: Provider<PluginDependency>) = with(provider.get()) {
    "$pluginId:$pluginId.gradle.plugin:$version"
}
