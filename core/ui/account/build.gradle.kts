plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.account"
}

dependencies {
    implementation(projects.core.ui.legacy.designsystem)

    implementation(libs.glide)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
