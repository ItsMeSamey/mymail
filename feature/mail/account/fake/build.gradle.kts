plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.mail.account.fake"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.feature.mail.account.api)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

codeCoverage {
    lineCoverage = 0
}
