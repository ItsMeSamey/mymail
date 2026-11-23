plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.feature.mcp.api"
    resourcePrefix = "mcp_"
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
