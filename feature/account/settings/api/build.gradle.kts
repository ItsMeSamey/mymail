plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.account.settings.api"
    resourcePrefix = "account_settings_api_"
}

dependencies {
    implementation(project(":native-ui"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.kotlinx.collections.immutable)
    implementation(projects.core.ui.navigation)
    implementation(projects.core.featureflag)
    implementation(projects.core.android.account)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
