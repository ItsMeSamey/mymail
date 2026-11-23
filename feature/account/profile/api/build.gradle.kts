plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.account.profile"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.core.architecture.api)
            api(projects.feature.account.api)
            api(projects.feature.account.avatar.api)
        }
    }
}

codeCoverage {
    lineCoverage = 0
}
