plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.legacy.ui.folder"
}

dependencies {
    implementation(projects.core.ui.legacy.designsystem)

    implementation(projects.core.android.account)
    implementation(projects.legacy.mailstore)
    implementation(projects.legacy.message)
    implementation(projects.feature.mail.account.api)
    implementation(projects.feature.mail.folder.api)

    implementation(libs.androidx.lifecycle.livedata.ktx)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
