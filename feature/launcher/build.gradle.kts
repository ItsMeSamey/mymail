plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.launcher"
    resourcePrefix = "launcher_"
}

dependencies {
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    implementation(projects.core.ui.theme.api)
    implementation(libs.androidx.fragment)

    implementation(projects.core.ui.navigation)

    implementation(project(":native-ui"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)

    implementation(projects.legacy.ui.base)

    implementation(projects.feature.onboarding.main)
    implementation(projects.feature.settings.import)

    implementation(projects.feature.account.api)
    implementation(projects.feature.account.edit)
    implementation(projects.feature.account.settings.api)
    implementation(projects.feature.account.setup)

    implementation(projects.feature.debugSettings)

    implementation(libs.androidx.activity)

}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
