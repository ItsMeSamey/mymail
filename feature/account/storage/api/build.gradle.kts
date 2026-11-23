plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.account.storage"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.feature.account.api)
            api(projects.feature.account.profile.api)
        }
    }
}

codeCoverage {
    lineCoverage = 0
}
