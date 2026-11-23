plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.mail.message.export"
    }
    sourceSets {
        commonMain.dependencies {
            implementation(libs.uri)
        }
    }
}
