plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.mail.message.list.internal"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Unit tests depend on code from the debug source set
disableReleaseUnitTests()

dependencies {
    implementation(projects.core.ui.legacy.designsystem)
    implementation(libs.android.material)
    implementation(libs.kotlinx.collections.immutable)
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.fragment)

    implementation(projects.feature.mail.message.list.api)

    implementation(projects.backend.api)
    implementation(projects.core.android.account)
    implementation(projects.core.android.common)
    implementation(projects.core.preference.api)
    implementation(projects.core.ui.native.common)
    implementation(projects.feature.mail.account.api)
    implementation(projects.feature.mail.folder.api)
    implementation(projects.feature.notification.api)
    implementation(projects.legacy.mailstore)
    implementation(projects.mail.common)

    testImplementation(projects.core.android.account.fake)
    testImplementation(projects.feature.notification.testing)

    testImplementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 4
    lineCoverage = 9
}
