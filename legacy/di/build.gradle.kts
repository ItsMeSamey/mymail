plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.legacy.di"

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    api(libs.koin.android)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
