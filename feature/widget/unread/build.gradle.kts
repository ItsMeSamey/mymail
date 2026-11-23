plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    implementation(projects.feature.mail.account.api)
    implementation(projects.core.ui.legacy.theme2.common)

    implementation(projects.legacy.ui.legacy)
    implementation(projects.legacy.core)
    implementation(projects.core.android.account)

    implementation(project(":native-ui"))
    implementation(projects.core.ui.theme.api)
    implementation(projects.core.ui.native.common)

    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.koin.test)
    testImplementation(libs.robolectric)
}

android {
    namespace = "app.smallthings.email.compat.feature.widget.unread"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

codeCoverage {
    branchCoverage = 10
    lineCoverage = 16
}
