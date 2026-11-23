plugins {
    id(EmailPlugins.Library.android)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    namespace = "app.smallthings.email.feature.widget.message.list"
}

dependencies {
    implementation(project(":native-ui"))
    implementation(projects.core.ui.legacy.theme2.common)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    implementation(projects.legacy.core)
    implementation(projects.legacy.logging)
    implementation(projects.legacy.ui.legacy)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
