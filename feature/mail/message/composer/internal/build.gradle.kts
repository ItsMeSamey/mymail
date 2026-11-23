plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.mail.message.composer.internal"
}

dependencies {
    implementation(projects.feature.mail.message.composer.api)
    implementation(project(":native-ui"))
    implementation(libs.androidx.fragment)

    implementation(libs.ksoup)
    implementation(projects.core.common)
    implementation(projects.core.ui.theme.api)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
