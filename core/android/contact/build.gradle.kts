plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.android.contact"
}

dependencies {
    implementation(projects.mail.common)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
