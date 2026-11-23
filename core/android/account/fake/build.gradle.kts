plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.core.android.account.fake"
}

dependencies {
    api(projects.core.android.account)
    api(projects.feature.mail.account.fake)
}

codeCoverage {
    lineCoverage = 0
}
