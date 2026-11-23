plugins {
    id(EmailPlugins.Library.jvm)
    alias(libs.plugins.android.lint)
}

dependencies {
    implementation(libs.jsoup)
}
