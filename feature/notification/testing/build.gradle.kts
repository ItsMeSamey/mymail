plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.notification.testing"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.feature.account.api)
            api(projects.feature.notification.api)
        }
    }
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
