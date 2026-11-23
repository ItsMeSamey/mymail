plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.core.preference.impl"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.core.preference.api)

            implementation(projects.core.common)
            implementation(projects.core.logging.api)
        }
    }
}

codeCoverage {
    branchCoverage = 6
    lineCoverage = 2
}
