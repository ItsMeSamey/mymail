plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.server.certificate"
    resourcePrefix = "account_server_certificate_"
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.ui.contract)
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(projects.feature.account.common)

    implementation(projects.mail.common)
    implementation(libs.okio)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)

}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
