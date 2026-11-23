plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    api(libs.androidx.recyclerview)
}

android {
    namespace = "app.smallthings.email.compat.ui.utils.linearlayoutmanager"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
