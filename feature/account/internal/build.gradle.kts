plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.feature.account.internal"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.feature.account.api)
            implementation(projects.core.common)
        }
    }
}
