plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    explicitApi()

    android {
        namespace = "app.smallthings.email.core.ui.contract"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.core.common)
            api(libs.androidx.lifecycle.viewmodel)
        }

        commonTest.dependencies {
            implementation(projects.core.testing)
        }
    }
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
