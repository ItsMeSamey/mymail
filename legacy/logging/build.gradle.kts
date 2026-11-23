plugins {
    id(EmailPlugins.Library.kmp)
}

kotlin {
    android {
        namespace = "app.smallthings.email.core.logging.legacy"
    }
}

codeCoverage {
    branchCoverage = 30
}
