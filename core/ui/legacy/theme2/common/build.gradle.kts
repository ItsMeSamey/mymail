plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.core.ui.legacy.theme2.common"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api(libs.androidx.appcompat)
    api(projects.core.ui.theme.api)

    testImplementation(libs.robolectric)
}
