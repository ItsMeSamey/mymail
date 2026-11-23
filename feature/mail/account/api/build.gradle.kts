plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.mail.account.api"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.feature.account.api)
        }
    }
}
