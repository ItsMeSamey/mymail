plugins {
    id(EmailPlugins.Library.kmp)
}

description = "Public constants (plugin id, CLI option names) shared between the PII-safe compiler plugin " +
    "and its Gradle subplugin."

kotlin {
    explicitApi()
    android {
        namespace = "app.smallthings.email.piisafe.annotation"
    }
}
