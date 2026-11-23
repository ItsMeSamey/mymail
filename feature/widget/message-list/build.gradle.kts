plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    implementation(project(":native-ui"))
    implementation(projects.core.ui.legacy.theme2.common)
    testImplementation(libs.robolectric)
    implementation(projects.legacy.core)
    implementation(projects.legacy.logging)
    implementation(projects.legacy.ui.legacy)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    namespace = "app.smallthings.email.compat.feature.widget.message.list"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
