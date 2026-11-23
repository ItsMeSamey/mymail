plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.search.legacy"
    }
    sourceSets {
        commonMain.dependencies {
            implementation(projects.feature.mail.account.api)
            implementation(projects.feature.mail.folder.api)
        }
    }
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
