plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.setting"
}

dependencies {
    api(libs.kotlinx.collections.immutable)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
