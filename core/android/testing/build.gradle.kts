plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.android.testing"
}

dependencies {
    api(projects.core.testing)
    api(projects.core.ui.contract)
    api(libs.kotlinx.coroutines.test)
    api(libs.turbine)

    implementation(projects.core.preference.api)
    implementation(projects.core.preference.impl)

    api(libs.assertk)
    implementation(libs.koin.test.junit4)
    implementation(libs.kotlin.test.junit)
    implementation(libs.robolectric)

    implementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
