plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.core.validation"
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.tb.mobile.components.core.outcome)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.reflect)
        }
    }
}

codeCoverage {
    branchCoverage = 68
}
