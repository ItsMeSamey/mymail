plugins {
    id(EmailPlugins.Library.android)
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "app.smallthings.email.core.android.account"
}

dependencies {
    api(projects.feature.account.api)
    api(projects.feature.account.storage.api)

    implementation(projects.feature.notification.api)
    api(projects.mail.common)

    implementation(projects.core.common)
    implementation(projects.core.preference.api)

    implementation(projects.feature.mail.account.api)
    implementation(projects.feature.mail.folder.api)

    implementation(projects.backend.api)

    testImplementation(projects.feature.account.fake)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 36
}
