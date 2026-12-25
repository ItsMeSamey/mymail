package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.SubTheme
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.notification.NotificationLightDecoder
import app.smallthings.email.legacy.preferences.Settings.BooleanSetting
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import app.smallthings.email.legacy.preferences.Settings.StringSetting
import app.smallthings.email.legacy.preferences.legacy.FolderClass
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class AccountSettingsUpgraderTest {

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Suppress("LongMethod")
    @Test
    fun `with combined settings upgrader`() {
        val accountSettingsDescriptions = mapOf(
            "notificationFolderMode" to versions(
                1 to StringSetting("FIRST_CLASS"),
                2 to null,
            ),
            "additional" to versions(
                3 to StringSetting("new"),
            ),
        )
        val folderSettingsUpgrader = FolderSettingsUpgrader(
            settingsDescriptions = mapOf(
                "notificationClass" to versions(
                    1 to StringSetting("NO_CLASS"),
                    2 to null,
                ),
                "notificationEnabled" to versions(
                    2 to BooleanSetting(false),
                ),
            ),
            upgraders = emptyMap(),
            generalSettingsManager = mock {
                on { getConfig() } doReturn
                    GeneralSettings(
                        platformConfigProvider = FakePlatformConfigProvider(),
                    )
            },
        )
        val combinedUpgraders = mapOf(
            2 to {
                CombinedSettingsUpgrader { account ->
                    val notificationFolderMode = account.settings["notificationFolderMode"]
                    account.copy(
                        folders = account.folders.map { folder ->
                            folder.copy(
                                settings = folder.settings.toMutableMap().apply {
                                    this["notificationEnabled"] = this["notificationClass"] == notificationFolderMode
                                },
                            )
                        },
                    )
                }
            },
        )
        val accountSettingsUpgrader = AccountSettingsUpgrader(
            identitySettingsUpgrader = irrelevantIdentitySettingsUpgrader(),
            folderSettingsUpgrader = folderSettingsUpgrader,
            serverSettingsUpgrader = irrelevantServerSettingsUpgrader(),
            latestVersion = 3,
            settingsDescriptions = accountSettingsDescriptions,
            upgraders = emptyMap(),
            combinedUpgraders = combinedUpgraders,
            generalSettingsManager = mock {
                on { getConfig() } doReturn
                    GeneralSettings(
                        platformConfigProvider = FakePlatformConfigProvider(),
                    )
            },
        )
        val account = ValidatedSettings.Account(
            uuid = "irrelevant",
            name = "irrelevant",
            incoming = irrelevantServer(),
            outgoing = irrelevantServer(),
            settings = mapOf(
                "notificationFolderMode" to "SECOND_CLASS",
            ),
            identities = emptyList(),
            folders = listOf(
                ValidatedSettings.Folder(
                    name = "folderOne",
                    settings = mapOf(
                        "notificationClass" to "FIRST_CLASS",
                    ),
                ),
                ValidatedSettings.Folder(
                    name = "folderTwo",
                    settings = mapOf(
                        "notificationClass" to "SECOND_CLASS",
                    ),
                ),
            ),
        )

        val result = accountSettingsUpgrader.upgrade(contentVersion = 1, account)

        assertThat(result).all {
            prop(ValidatedSettings.Account::settings).isEqualTo(mapOf("additional" to "new"))
            prop(ValidatedSettings.Account::folders).containsExactlyInAnyOrder(
                ValidatedSettings.Folder(
                    name = "folderOne",
                    settings = mapOf(
                        "notificationEnabled" to false,
                    ),
                ),
                ValidatedSettings.Folder(
                    name = "folderTwo",
                    settings = mapOf(
                        "notificationEnabled" to true,
                    ),
                ),
            )
        }
    }

    private fun irrelevantIdentitySettingsUpgrader(): IdentitySettingsUpgrader {
        return IdentitySettingsUpgrader(
            settingsDescriptions = emptyMap(),
            upgraders = emptyMap(),
            generalSettingsManager = mock {
                on { getConfig() } doReturn
                    GeneralSettings(
                        platformConfigProvider = FakePlatformConfigProvider(),
                    )
            },
        )
    }

    private fun irrelevantServerSettingsUpgrader(): ServerSettingsUpgrader {
        return ServerSettingsUpgrader(
            settingsDescriptions = emptyMap(),
            upgraders = emptyMap(),
            generalSettingsManager = mock {
                on { getConfig() } doReturn
                    GeneralSettings(
                        platformConfigProvider = FakePlatformConfigProvider(),
                    )
            },
        )
    }

    private fun irrelevantServer(): ValidatedSettings.Server {
        return ValidatedSettings.Server(type = "irrelevant", settings = emptyMap(), extras = emptyMap())
    }
}

private class FakePlatformConfigProvider : PlatformConfigProvider {
    override val isDebug: Boolean
        get() = true
}

class BackupPolicyTest {
    @Test
    fun nativeFolderAndThemeWireMatchesTypedEnums() {
        assertEquals(listOf("NO_CLASS", "INHERITED", "FIRST_CLASS", "SECOND_CLASS"), FolderClass.entries.map { it.name })
        assertEquals(
            listOf("NONE", "ALL", "FIRST_CLASS", "FIRST_AND_SECOND_CLASS", "NOT_SECOND_CLASS"),
            FolderMode.entries.map { it.name },
        )
        assertEquals(listOf("LIGHT", "DARK", "FOLLOW_SYSTEM"), AppTheme.entries.map { it.name })
        val map = mutableMapOf<String, Any?>("theme" to AppTheme.DARK, "messageViewTheme" to AppTheme.DARK)
        BackupEdits.bind(24).upgrade(map)
        assertEquals(SubTheme.USE_GLOBAL, map["messageViewTheme"])
        map["messageViewTheme"] = AppTheme.LIGHT
        BackupEdits.bind(24).upgrade(map)
        assertEquals(SubTheme.LIGHT, map["messageViewTheme"])
    }

    @Test
    fun typedReadFailureStopsTheSequenceAtTheOldBoundary() {
        val map = mutableMapOf<String, Any?>(
            "archiveFolderName" to "-NONE-",
            "autoExpandFolderName" to 42,
            "draftsFolderName" to "-NONE-",
        )
        assertFailsWith<ClassCastException> { BackupEdits.bind(53).upgrade(map) }
        assertTrue(map.containsKey("archiveFolderName"))
        assertEquals(null, map["archiveFolderName"])
        assertEquals("-NONE-", map["draftsFolderName"])
        assertFailsWith<NullPointerException> { BackupEdits.bind(74).upgrade(map) }
        BackupEdits.bind(91).upgrade(map)
        assertTrue(map.containsKey("sendClientInfo"))
        assertEquals(null, map["sendClientInfo"])
    }

    @Test
    fun primitiveAndPlatformBindingsKeepTheirOriginalTypes() {
        val map = mutableMapOf<String, Any?>(
            "led" to true, "ledColor" to -65536, "chipColor" to 0xff0000,
            "registeredNameColor" to 0xff00008f.toInt(), "fontSizeMessageViewContent" to 2,
        )
        BackupEdits.bind(80, NotificationLightDecoder()).upgrade(map)
        assertEquals("AccountColor", map["notificationLight"])
        BackupEdits.bind(79).upgrade(map)
        assertEquals(0xff1093f5.toInt(), map["registeredNameColor"])
        BackupEdits.bind(31).upgrade(map)
        assertEquals(75, map["fontSizeMessageViewContentPercent"])
        BackupEdits.bind(81).upgrade(map)
        assertEquals(false, map["useCompression"])
        BackupEdits.bind(54).upgrade(map)
        assertEquals("MANUAL", map["spamFolderSelection"])
        BackupEdits.bind(89).upgrade(map)
        assertEquals("ShowPreviousMessage", map["messageViewPostDeleteAction"])
    }

    @Test
    fun selectionKeepsDuplicateFileRowsAndNeverWidensARequest() {
        val rows = intArrayOf(4, 0, 0, 2, 3, -1, 3, 0, 0, -1)
        assertEquals(listOf(-1, 2, 0, 1, 3), BackupPolicy.project(1, 1, rows).toList())
        assertEquals(listOf(0, 0), BackupPolicy.project(1, 2, intArrayOf(1, 0)).toList())
        assertFalse("enableDebugLogging" in BackupPolicy.debug)
        assertEquals("false", BackupPolicy.release["enableDebugLogging"])
        assertEquals("", BackupPolicy.release["language"])
        assertEquals("role", BackupPolicy.accounts["autoExpandFolderName"])
        assertEquals("retired", BackupPolicy.folders["integrate"])
        assertEquals(1, Settings.promptsV1(2, 1, 7))
        assertEquals(6, Settings.promptsV1(0, 0, 7))
    }
}

class ServerSettingsUpgraderTest {
    private val upgrader = ServerSettingsUpgrader(generalSettingsManager = mock())

    @Test
    fun `upgrade from version 1 to 92`() {
        val server = ValidatedSettings.Server(
            type = "SMTP",
            settings = mapOf(
                "host" to "smtp.domain.example",
                "port" to 465,
                "connectionSecurity" to "SSL_TLS_OPTIONAL",
                "authenticationType" to "PLAIN",
                "username" to "user",
                "password" to null,
                "clientCertificateAlias" to null,
            ),
            extras = emptyMap(),
        )

        val upgradedServer = upgrader.upgrade(targetVersion = 92, contentVersion = 1, server)

        assertThat(upgradedServer).isEqualTo(
            server.copy(
                settings = server.settings + ("connectionSecurity" to "SSL_TLS_REQUIRED"),
            ),
        )
    }
}

class ServerSettingsValidatorTest {
    private val validator = ServerSettingsValidator()

    @Test
    fun `valid server settings`() {
        val result = validator.validate(contentVersion = 1, SERVER)

        assertThat(result).isEqualTo(VALIDATED_SERVER)
    }

    @Test
    fun `valid server settings with password`() {
        val server = SERVER.copy(password = "password")

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("password" to "password")),
        )
    }

    @Test
    fun `valid server settings with client certificate alias`() {
        val server = SERVER.copy(clientCertificateAlias = "alias")

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("clientCertificateAlias" to "alias")),
        )
    }

    @Test
    fun `valid server settings with arbitrary extras`() {
        val extras = mapOf("extra1" to "value1", "extra2" to "value2")
        val server = SERVER.copy(extras = extras)

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(VALIDATED_SERVER.copy(extras = extras))
    }

    // TODO: We currently allow the host value to be missing, but probably shouldn't
    @Test
    fun `missing host value`() {
        val server = SERVER.copy(host = null)

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("host" to null)),
        )
    }

    // TODO: We currently fall back to a default value of -1, but probably shouldn't
    @Test
    fun `missing port value`() {
        val server = SERVER.copy(port = null)

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("port" to -1)),
        )
    }

    // TODO: We currently fall back to a default value of -1, but probably shouldn't
    @Test
    fun `invalid port value`() {
        val server = SERVER.copy(port = "invalid")

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("port" to -1)),
        )
    }

    // TODO: We currently fall back to a default value of SSL_TLS_REQUIRED, but probably shouldn't
    @Test
    fun `missing connection security value`() {
        val server = SERVER.copy(connectionSecurity = null)

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("connectionSecurity" to "SSL_TLS_REQUIRED")),
        )
    }

    // TODO: We currently fall back to a default value of SSL_TLS_REQUIRED, but probably shouldn't
    @Test
    fun `invalid connection security value`() {
        val server = SERVER.copy(connectionSecurity = "invalid")

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("connectionSecurity" to "SSL_TLS_REQUIRED")),
        )
    }

    @Test
    fun `missing authentication type value`() {
        val server = SERVER.copy(authenticationType = null)

        assertFailure {
            validator.validate(contentVersion = 1, server)
        }.isInstanceOf<InvalidSettingValueException>()
            .hasMessage("Missing 'authenticationType' value")
    }

    @Test
    fun `invalid authentication type value`() {
        val server = SERVER.copy(authenticationType = "invalid")

        assertFailure {
            validator.validate(contentVersion = 1, server)
        }.isInstanceOf<InvalidSettingValueException>()
            .hasMessage("Missing 'authenticationType' value")
    }

    @Test
    fun `missing username value`() {
        val server = SERVER.copy(username = null)

        val result = validator.validate(contentVersion = 1, server)

        assertThat(result).isEqualTo(
            VALIDATED_SERVER.copy(settings = VALIDATED_SERVER.settings + ("username" to "")),
        )
    }

    @Test
    fun `missing connection security value in version 92`() {
        val server = SERVER.copy(connectionSecurity = null)

        assertFailure {
            validator.validate(contentVersion = 92, server)
        }.isInstanceOf<InvalidSettingValueException>()
            .hasMessage("Missing 'connectionSecurity' value")
    }

    companion object {
        private val SERVER = SettingsFile.Server(
            type = "IMAP",
            host = "imap.domain.example",
            port = "993",
            connectionSecurity = "SSL_TLS_REQUIRED",
            authenticationType = "PLAIN",
            username = "user",
            password = null,
            clientCertificateAlias = null,
            extras = mapOf(
                "autoDetectNamespace" to "true",
                "PATH_PREFIX_KEY" to "",
            ),
        )

        private val VALIDATED_SERVER = ValidatedSettings.Server(
            type = "imap",
            settings = mapOf(
                "host" to "imap.domain.example",
                "port" to 993,
                "connectionSecurity" to "SSL_TLS_REQUIRED",
                "authenticationType" to "PLAIN",
                "username" to "user",
                "password" to null,
                "clientCertificateAlias" to null,
            ),
            extras = mapOf(
                "autoDetectNamespace" to "true",
                "PATH_PREFIX_KEY" to "",
            ),
        )
    }
}
