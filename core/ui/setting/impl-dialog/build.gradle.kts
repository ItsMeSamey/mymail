plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.setting.dialog"
    resourcePrefix = "core_ui_setting_dialog_"
}

dependencies {
    implementation(projects.core.ui.setting.api)
    implementation(projects.core.ui.setting.component)
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
