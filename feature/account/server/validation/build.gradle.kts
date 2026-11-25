plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.server.validation"
    resourcePrefix = "account_server_validation_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Unit tests depend on code from the debug source set
disableReleaseUnitTests()

dependencies {
    implementation(project(":native-ui"))
    implementation(projects.core.ui.theme.api)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity)
    implementation(projects.core.ui.contract)
    implementation(projects.core.common)

    implementation(projects.mail.common)
    implementation(projects.mail.protocols.imap)
    implementation(projects.mail.protocols.pop3)
    implementation(projects.mail.protocols.smtp)

    implementation(projects.feature.account.api)
    implementation(projects.feature.account.common)
    implementation(projects.feature.account.oauth)
    implementation(projects.feature.account.server.certificate)
    testImplementation(projects.core.android.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 13
    lineCoverage = 6
}
