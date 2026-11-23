plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.core.file"
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.uri)
            api(libs.tb.mobile.components.core.outcome)

            implementation(libs.kotlinx.io.core)
        }
        androidHostTest.dependencies {
            implementation(libs.robolectric)
        }
    }
}

codeCoverage {
    branchCoverage = 39
    lineCoverage = 61
}
