plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.account.avatar.impl"
    resourcePrefix = "account_avatar_"
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
    implementation(libs.glide)
    implementation(projects.core.file)

    implementation(projects.feature.account.avatar.api)

    testImplementation(projects.core.testing)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
