plugins {
    id(EmailPlugins.Library.android)
    alias(libs.plugins.kotlin.parcelize)
}

android {
    // Using "importing" because "import" is not allowed in Java package names (it's fine with Kotlin, though)
    namespace = "app.smallthings.email.compat.feature.settings.importing"
    resourcePrefix = "settings_import_"
}

dependencies {
    api(libs.androidx.activity)

    implementation(projects.core.ui.theme.api)
    implementation(projects.core.common)
    implementation(projects.mail.protocols.imap)
    testImplementation(libs.robolectric)
    implementation(projects.legacy.core)
    implementation(projects.legacy.ui.base)
    implementation(projects.core.ui.legacy.designsystem)

    implementation(projects.feature.account.oauth)
    implementation(libs.appauth)

    implementation(libs.androidx.fragment)
    implementation(project(":native-ui"))
    implementation(libs.androidx.constraintlayout)
    implementation(libs.fastadapter)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 3
    lineCoverage = 4
}
