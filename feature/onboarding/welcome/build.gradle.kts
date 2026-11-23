plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.onboarding.welcome"
    resourcePrefix = "onboarding_welcome_"
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.ui.theme.api)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
