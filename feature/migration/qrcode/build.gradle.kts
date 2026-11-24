plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.migration.qrcode"
    resourcePrefix = "migration_qrcode_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(projects.core.common)
    implementation(projects.core.android.account)
    implementation(projects.core.featureflag)
    implementation(projects.feature.mail.folder.api)
    implementation(projects.legacy.common)
    implementation(projects.legacy.logging)
    implementation(projects.legacy.ui.base)
    implementation(projects.core.ui.contract)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.moshi)
    implementation(libs.okio)
    implementation(libs.zxing)

    testImplementation(projects.core.android.testing)
    testImplementation(libs.robolectric)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 1
}
