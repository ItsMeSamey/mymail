// Email for Android
rootProject.name = "email"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("build-plugin")
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("io.github.ben-manes.versions") version "0.67.0"
}

dependencyResolutionManagement {
    // The pinned native View library declares repositories; settings remain authoritative.
    repositoriesMode = RepositoriesMode.PREFER_SETTINGS
    repositories {
        mavenLocal {
            content {
                includeGroupAndSubgroups("net.thunderbird.components")
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        maven(url = "https://jitpack.io") {
            mavenContent {
                includeGroup("com.github.ByteHamster")
                includeGroup("com.github.cketti")
            }
        }
        maven(url = "https://central.sonatype.com/repository/maven-snapshots/") {
            mavenContent {
                snapshotsOnly()
                includeGroupAndSubgroups("net.thunderbird.components")
            }
        }
        mavenCentral()
    }
}

include(
    ":app-email",
)


include(
    ":app-common",
    ":app-composition",
)

include(
    ":feature:launcher",
)

include(
    ":feature:mcp:api",
    ":feature:mcp:impl",
)

include(
    ":feature:account:api",
    ":feature:account:internal",
    ":feature:account:avatar:api",
    ":feature:account:avatar:impl",
    ":feature:account:core",
    ":feature:account:common",
    ":feature:account:edit",
    ":feature:account:fake",
    ":feature:account:oauth",
    ":feature:account:profile:api",
    ":feature:account:settings:api",
    ":feature:account:settings:impl",
    ":feature:account:server:certificate",
    ":feature:account:server:settings",
    ":feature:account:server:validation",
    ":feature:account:setup",
    ":feature:account:storage:api",
    ":feature:account:storage:legacy",
)

include(
    ":feature:autodiscovery:api",
    ":feature:autodiscovery:autoconfig",
    ":feature:autodiscovery:service",
    ":feature:autodiscovery:demo",
)

include(
    ":feature:mail:account:api",
    ":feature:mail:account:fake",
    ":feature:mail:folder:api",
    ":feature:mail:message:api",
    ":feature:mail:message:composer:api",
    ":feature:mail:message:composer:internal",
    ":feature:mail:message:list:api",
    ":feature:mail:message:list:internal",
    ":feature:mail:message:export:api",
    ":feature:mail:message:export:impl-eml",
    ":feature:mail:message:reader:api",
    ":feature:mail:message:reader:impl",
    ":feature:mail:storage:global-db-migration:api",
    ":feature:mail:storage:global-db-migration:internal",
)

include(
    ":feature:migration:qrcode",
)

include(
    ":feature:navigation:drawer:api",
    ":feature:navigation:drawer:dropdown",
)

include(
    ":feature:notification:api",
    ":feature:notification:impl",
    ":feature:notification:testing",
)

include(
    ":feature:onboarding:main",
    ":feature:onboarding:welcome",
    ":feature:onboarding:permissions",
)

include(
    ":feature:search:impl-legacy",
)

include(
    ":feature:settings:import",
)


include(
    ":feature:widget:message-list",
    ":feature:widget:message-list-native",
    ":feature:widget:shortcut",
    ":feature:widget:unread",
)

include(
    ":core:architecture:api",
    ":core:common",
    ":core:configstore:api",
    ":core:configstore:impl-backend",
    ":core:configstore:testing",
    ":core:featureflag",
    ":core:logging:api",
    ":core:logging:internal",
    ":core:file",
    ":core:mail:mailserver",
    ":core:preference:api",
    ":core:preference:impl",
    ":core:testing",
    ":core:validation",
)

include(
    ":core:android:account",
    ":core:android:account:fake",
    ":core:android:common",
    ":core:android:contact",
    ":core:android:network",
    ":core:android:permissions",
    ":core:android:testing",
    ":core:android:webkit",
)

include(
    ":core:ui:contract",
    ":core:ui:setting:api",
    ":core:ui:setting:component",
    ":core:ui:setting:impl-dialog",
)

include(
    ":core:ui:account",
    ":core:ui:animation:manager",
    ":core:ui:native:common",
    ":core:ui:legacy:designsystem",
    ":core:ui:legacy:theme2:common",
    ":core:ui:legacy:theme2:compat",
    ":core:ui:legacy:theme2:email",
    ":core:ui:navigation",
    ":core:ui:theme:api",
    ":core:ui:theme:manager",
)

include(
    ":mail:common",
    ":mail:testing",
    ":mail:protocols:imap",
    ":mail:protocols:pop3",
    ":mail:protocols:smtp",
)

include(
    ":backend:api",
    ":backend:testing",
    ":backend:imap",
    ":backend:pop3",
    ":backend:demo",
)

include(
    ":legacy:logging",
    ":legacy:common",
    ":legacy:core",
    ":legacy:crypto-openpgp",
    ":legacy:di",
    ":legacy:mailstore",
    ":legacy:message",
    ":legacy:storage",
    ":legacy:ui:base",
    ":legacy:ui:folder",
    ":legacy:ui:legacy",
)

include(
    ":ui-utils:item-touch-helper",
    ":ui-utils:linear-layout-manager",
    ":ui-utils:toolbar-bottom-sheet",
)

include(":plugins:openpgp-api-lib:openpgp-api")

include(
    ":cli:autodiscovery-cli",
    ":cli:html-cleaner-cli",
    ":cli:resource-mover-cli",
    ":cli:translation-cli",
    ":cli:weblate-cli",
)

include(
    ":library:html-cleaner",
    ":library:token-auto-complete",
    ":library:pii-safe:annotations",
    ":library:pii-safe:compiler-plugin",
)

include(
    ":quality:konsist",
)

include(
    ":feature:debug-settings",
)

check(JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_21)) {
    """
        Java 21+ is required to build Email for Android.
        But it found an incompatible Java version ${{ JavaVersion.current() }}.

        Java Home: [${System.getProperty("java.home")}]

        Please install Java 21+ and set JAVA_HOME to the directory containing the Java 21+ installation.
        https://developer.android.com/build/jdks#jdk-config-in-studio
    """.trimIndent()
}

// Retained native Android View components, pinned to the shared application library.
apply(from = "gradle/native-ui.settings.gradle")
