plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.core.logging"
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.uri)
        }
    }
}
