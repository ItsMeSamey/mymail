plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.common"
    resourcePrefix = "account_common_"
}

dependencies {
    implementation(projects.core.common)

    implementation(projects.feature.account.api)

    implementation(projects.mail.common)

}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
