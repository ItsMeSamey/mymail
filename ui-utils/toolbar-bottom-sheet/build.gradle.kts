plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    api(libs.androidx.appcompat)
    api(libs.android.material)
    api(libs.androidx.coordinatorlayout)

    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.viewmodel)
}

android {
    namespace = "app.smallthings.email.compat.ui.utils.bottomsheet"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
