plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.core.ui.legacy.theme2.compat"
}

dependencies {
    implementation(projects.core.ui.legacy.theme2.common)
}
