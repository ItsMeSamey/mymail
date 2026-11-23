plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.onboarding.main"
    resourcePrefix = "onboarding_main_"
}

dependencies {
    implementation(libs.androidx.fragment)

    implementation(project(":native-ui"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)

    implementation(projects.core.common)
    implementation(projects.core.ui.navigation)
    implementation(projects.feature.onboarding.welcome)
    implementation(projects.feature.account.setup)
    implementation(projects.feature.settings.import)
    implementation(projects.feature.onboarding.permissions)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
