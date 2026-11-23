plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.notification.api"
        androidResources.enable = true
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.feature.account.api)

            implementation(projects.core.common)
            implementation(projects.core.featureflag)
        }
        commonTest.dependencies {
            implementation(projects.feature.notification.testing)
        }
        androidMain.dependencies {
            implementation(project(":native-ui"))
            implementation(projects.core.ui.theme.api)
            implementation(libs.androidx.lifecycle.runtime.ktx)
            implementation(libs.androidx.fragment)
        }
        androidHostTest.dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
        }
        jvmTest.dependencies {
            implementation(libs.mockito.kotlin)
        }
    }
}


codeCoverage {
    branchCoverage = 46
    lineCoverage = 23
}
