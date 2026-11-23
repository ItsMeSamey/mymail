plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.theme.api"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api(project(":native-ui"))
    implementation(libs.androidx.appcompat)

    testImplementation(projects.core.android.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}

codeCoverage {
    lineCoverage = 0
}
