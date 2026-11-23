plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.mail.message.export.eml"
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.feature.mail.message.export.api)

            implementation(projects.core.file)

            implementation(libs.kotlinx.io.core)
            implementation(libs.uri)
        }
    }
}
