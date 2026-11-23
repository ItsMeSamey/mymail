plugins {
    id(EmailPlugins.Library.kmp)
    alias(libs.plugins.tb.piisafe)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.mail.message"
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.uri)
            api(projects.core.architecture.api)
            implementation(projects.feature.account.api)
            api(projects.feature.mail.folder.api)
        }
    }
}
