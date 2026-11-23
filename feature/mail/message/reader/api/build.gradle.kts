plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.mail.message.reader.api"
        androidResources {
            enable = true
        }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.common)
            implementation(projects.core.ui.contract)
            implementation(projects.core.featureflag)
            implementation(projects.feature.account.api)

        }
        androidMain.dependencies {
            implementation(project(":native-ui"))
            implementation(libs.glide)
            implementation(projects.core.ui.theme.api)
        }
    }
}

codeCoverage {
    lineCoverage = 0
}
