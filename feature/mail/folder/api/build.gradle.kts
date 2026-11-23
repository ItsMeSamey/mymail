plugins {
    id(EmailPlugins.Library.kmp)
    alias(libs.plugins.tb.piisafe)
}

kotlin {
    explicitApi()

    android {
        namespace = "app.smallthings.email.feature.mail.folder.api"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.core.architecture.api)
            implementation(projects.core.common)
            implementation(projects.feature.account.api)
            implementation(projects.feature.mail.account.api)
        }
    }
}

codeCoverage {
    lineCoverage = 0
}
