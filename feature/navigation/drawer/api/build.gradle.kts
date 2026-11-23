plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.navigation.drawer.api"
    resourcePrefix = "navigation_drawer_"
}

codeCoverage {
    lineCoverage = 0
}

dependencies {
    api(libs.androidx.appcompat)
    api(projects.feature.account.api)
    api(projects.feature.mail.folder.api)
}
