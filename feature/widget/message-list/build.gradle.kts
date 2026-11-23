plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    implementation(projects.legacy.core)
    implementation(projects.legacy.logging)
    implementation(projects.legacy.ui.legacy)
}

android {
    namespace = "app.smallthings.email.compat.feature.widget.message.list"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
