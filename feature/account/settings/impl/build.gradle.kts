plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.account.settings"
    resourcePrefix = "account_settings_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    testImplementation(projects.core.testing)
    testImplementation(projects.core.android.testing)
    implementation(projects.core.ui.theme.api)
    testImplementation(libs.robolectric)
    testImplementation(libs.glide)
    implementation(project(":native-ui"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.kotlinx.collections.immutable)
    api(projects.feature.account.api)
    api(projects.feature.account.settings.api)
    implementation(projects.feature.account.core)
    implementation(projects.feature.account.avatar.api)
    implementation(projects.feature.account.avatar.impl)
    implementation(projects.legacy.ui.legacy)

    implementation(projects.core.featureflag)
    implementation(projects.core.android.account)
    implementation(projects.feature.mail.account.api)
    implementation(projects.core.file)
    implementation(projects.core.validation)

    implementation(projects.core.ui.setting.api)
    implementation(projects.core.ui.setting.component)

    implementation(projects.legacy.logging)
    implementation(projects.core.ui.contract)
    implementation(projects.core.ui.navigation)
    implementation(projects.core.common)

    implementation(libs.uri)

    implementation(projects.feature.launcher)

    debugImplementation(projects.core.ui.setting.implDialog)

}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 4
}
