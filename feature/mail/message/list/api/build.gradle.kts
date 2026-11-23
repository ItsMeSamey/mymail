plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.mail.message.list"
}

dependencies {
    implementation(projects.core.ui.theme.api)
    implementation(project(":native-ui"))
    api(libs.kotlinx.collections.immutable)
    implementation(libs.glide)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    api(libs.tb.mobile.components.core.outcome)

    implementation(projects.core.android.account)
    implementation(projects.core.common)
    implementation(projects.core.featureflag)
    implementation(projects.core.preference.api)
    implementation(projects.core.ui.native.common)
    implementation(projects.feature.account.api)
    implementation(projects.feature.mail.account.api)
    implementation(projects.feature.mail.folder.api)
    implementation(projects.feature.notification.api)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
