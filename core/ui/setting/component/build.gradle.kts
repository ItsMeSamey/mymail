plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.ui.setting.component"
    resourcePrefix = "core_ui_setting_component_"
}

dependencies {
    api(project(":native-ui"))
    implementation(projects.core.ui.theme.api)
    implementation(projects.core.ui.setting.api)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
