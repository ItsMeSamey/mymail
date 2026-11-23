plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.mail.message.composer"
}

dependencies {
    api(projects.core.common)
    api(projects.core.android.webkit)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
