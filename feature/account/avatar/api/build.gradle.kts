plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.account.avatar"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.feature.account.api)
            api(libs.uri)
        }
    }
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
