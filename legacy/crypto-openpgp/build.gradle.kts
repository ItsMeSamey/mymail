plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    implementation(projects.legacy.core)
}

android {
    namespace = "app.smallthings.email.legacy.crypto.openpgp"
}

codeCoverage {
    lineCoverage = 67
}
