plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.navigation.drawer.dropdown"
    resourcePrefix = "navigation_drawer_dropdown_"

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
    api(projects.feature.navigation.drawer.api)
    api(libs.androidx.drawerlayout)
    implementation(project(":native-ui"))
    implementation(projects.core.ui.legacy.designsystem)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(projects.core.ui.theme.api)
    implementation(libs.kotlinx.collections.immutable)

    implementation(projects.core.android.account)
    implementation(projects.core.ui.contract)

    implementation(projects.feature.account.avatar.impl)
    implementation(projects.feature.mail.account.api)
    implementation(projects.feature.mail.folder.api)
    implementation(projects.feature.notification.api)

    implementation(projects.feature.search.implLegacy)
    implementation(projects.legacy.mailstore)
    implementation(projects.legacy.message)
    implementation(projects.legacy.ui.folder)
    implementation(projects.core.featureflag)

    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.robolectric)

    // Fakes
    debugImplementation(projects.feature.account.fake)
    testImplementation(projects.feature.account.fake)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 9
}
