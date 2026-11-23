plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.core.ui.nativeui.common"
    resourcePrefix = "core_ui_common_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api(projects.core.ui.contract)
    api(project(":native-ui"))

    implementation(projects.core.ui.theme.api)
    implementation(projects.core.ui.legacy.theme2.common)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(projects.core.common)

    api(libs.androidx.lifecycle.viewmodel)
    api(libs.kotlinx.datetime)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.window)

    testImplementation(projects.core.android.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}

codeCoverage {
    branchCoverage = 2
    lineCoverage = 8
}
