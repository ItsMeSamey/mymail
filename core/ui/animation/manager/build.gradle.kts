plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.animation.manager"
}

dependencies {
    implementation(projects.core.preference.api)
}
