plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    implementation(projects.legacy.ui.legacy)
    implementation(projects.legacy.core)
    implementation(projects.core.android.account)
}

android {
    namespace = "app.smallthings.email.compat.feature.widget.shortcut"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
