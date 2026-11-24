plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.mcp.impl"
    resourcePrefix = "mcp_"

    buildFeatures {
        aidl = true
    }

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
        // The library's input fixtures use a separate APK, without personal-app OAuth callbacks.
        testApplicationId = "app.smallthings.email.mcp.tests"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api(projects.feature.mcp.api)

    implementation(projects.legacy.core)
    implementation(projects.legacy.mailstore)
    implementation(projects.legacy.ui.base)
    implementation(projects.core.android.account)
    implementation(projects.core.preference.api)
    implementation(projects.core.ui.theme.api)
    implementation(projects.core.ui.navigation)
    implementation(project(":native-ui"))

    implementation(libs.androidx.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.work.runtime)
    implementation(libs.moshi)
    implementation(libs.okio)
    implementation(libs.mime4j.dom)
    implementation(libs.mime4j.core)

    testImplementation(projects.core.testing)
    testImplementation(projects.core.android.testing)
    testImplementation(projects.feature.mail.message.composer.api)
    testImplementation(projects.legacy.logging)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit.ktx)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
