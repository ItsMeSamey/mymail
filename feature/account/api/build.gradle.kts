plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.account"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.core.architecture.api)
        }
    }
}

codeCoverage {
    lineCoverage = 8
}
