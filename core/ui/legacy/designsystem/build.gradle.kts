plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.core.ui.legacy.designsystem"
}

dependencies {
    api(projects.core.ui.legacy.theme2.common)
}

codeCoverage {
    lineCoverage = 0
}
