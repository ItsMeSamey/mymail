plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.core.configstore.testing"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.core.configstore.api)
        }
    }
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
