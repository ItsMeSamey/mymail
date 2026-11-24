plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.server.settings"
    resourcePrefix = "account_server_settings_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":native-ui"))
    implementation(projects.core.ui.theme.api)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.fragment)
    implementation(libs.kotlinx.collections.immutable)
    implementation(projects.core.ui.contract)
    implementation(projects.core.common)
    implementation(projects.core.validation)

    implementation(projects.legacy.logging)
    implementation(projects.mail.common)
    implementation(projects.mail.protocols.imap)

    implementation(projects.feature.account.common)
    implementation(projects.feature.account.api)
    implementation(libs.androidx.biometric)

    testImplementation(projects.core.android.testing)
    testImplementation(libs.robolectric)
}

codeCoverage {
    branchCoverage = 1
    lineCoverage = 3
}
