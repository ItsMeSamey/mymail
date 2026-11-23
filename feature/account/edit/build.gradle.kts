plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.edit"
    resourcePrefix = "account_edit_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Unit tests depend on code from the debug source set
disableReleaseUnitTests()

dependencies {
    testImplementation(projects.core.android.testing)
    implementation(project(":native-ui"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.10.0")

    implementation(projects.core.common)
    implementation(projects.core.validation)
    implementation(projects.core.ui.contract)
    implementation(projects.core.ui.theme.api)
    implementation(projects.core.ui.navigation)

    implementation(projects.mail.common)

    implementation(projects.feature.account.api)
    implementation(projects.feature.account.common)
    implementation(projects.feature.account.oauth)
    implementation(projects.feature.account.server.settings)
    implementation(projects.feature.account.server.certificate)
    implementation(projects.feature.account.server.validation)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(projects.mail.protocols.imap)
}

codeCoverage {
    branchCoverage = 2
    lineCoverage = 8
}
