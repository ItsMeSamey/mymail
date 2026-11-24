plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.debug.settings"
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.ui.theme.api)
    implementation(projects.core.ui.contract)
    implementation(project(":native-ui"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.collections.immutable)
    implementation(projects.core.ui.navigation)
    implementation(projects.core.featureflag)
    implementation(projects.feature.account.api)
    implementation(projects.feature.account.profile.api)
    implementation(projects.feature.notification.api)
    implementation(projects.core.android.common)

    testImplementation(projects.core.testing)
    testImplementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
