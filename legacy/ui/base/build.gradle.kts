plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    implementation(project(":native-ui"))
    implementation(projects.core.ui.theme.api)
    implementation(projects.legacy.core)
    implementation(projects.legacy.logging)

    api(projects.core.ui.theme.manager)
    api(projects.core.ui.animation.manager)

    api(libs.androidx.appcompat)
    api(libs.androidx.activity)
    api(libs.androidx.navigation.fragment)
    api(libs.androidx.navigation.ui)
    api(libs.androidx.lifecycle.livedata.ktx)

    implementation(libs.androidx.biometric)
}

android {
    namespace = "app.smallthings.email.legacy.ui.base"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
