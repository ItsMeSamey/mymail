plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.oauth"
    resourcePrefix = "account_oauth_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    testImplementation(projects.core.android.testing)
    implementation(projects.mail.protocols.imap)
    implementation(projects.core.preference.api)
    implementation(projects.core.common)
    implementation(projects.core.ui.contract)
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(projects.legacy.logging)
    implementation(projects.mail.common)

    implementation(projects.feature.account.common)

    implementation(libs.appauth)


    testImplementation(libs.robolectric)
    testImplementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 7
    lineCoverage = 5
}
