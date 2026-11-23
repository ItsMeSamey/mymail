plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.theme.api"
}

dependencies {
    api(project(":native-ui"))
    implementation(libs.android.material)
}

codeCoverage {
    lineCoverage = 0
}
