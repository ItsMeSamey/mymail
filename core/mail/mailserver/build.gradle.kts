plugins {
    id(EmailPlugins.Library.jvm)
    alias(libs.plugins.android.lint)
}

codeCoverage {
    lineCoverage = 0
}
