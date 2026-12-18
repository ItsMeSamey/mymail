package app.smallthings.email.legacy.preferences

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.extracting
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import app.smallthings.email.legacy.preferences.SettingsFile.Account
import app.smallthings.email.legacy.preferences.SettingsFile.Identity
import app.smallthings.email.legacy.preferences.SettingsFile.Server
import java.util.UUID
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Test
import org.mockito.kotlin.mock

class SettingsFileParserTest : RobolectricTest() {
    private val parser = SettingsFileParser()

    @Test
    fun `version 113 reader keeps known settings from version 115 privacy export`() {
        val parsed = parser.parseSettings(
            """
            <k9settings format="1" version="115">
              <global>
                <value key="hideTimeZone">true</value>
                <value key="client_id_preset_key">thunderbird_desktop</value>
              </global>
            </k9settings>
            """.trimIndent().byteInputStream(),
        )
        val version113Descriptions = mapOf(
            "hideTimeZone" to versions(32 to Settings.BooleanSetting(false)),
        )
        val validated = Settings.validate(
            parsed.contentVersion, version113Descriptions, requireNotNull(parsed.globalSettings), true,
        )
        val compatible = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion = 113,
            version = parsed.contentVersion,
            upgraders = emptyMap(),
            settingsDescriptions = version113Descriptions,
            settings = validated,
            generalSettingsManager = mock(),
        )
        assertThat(parsed.contentVersion).isEqualTo(115)
        assertThat(compatible).isEqualTo(mapOf("hideTimeZone" to true))
    }


    @Test
    fun `parseSettings() should return accounts`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = parser.parseSettings(inputStream)

        assertThat(results.accounts).isNotNull().all {
            hasSize(1)
            index(0).all {
                prop(Account::uuid).isEqualTo(accountUuid)
                prop(Account::name).isEqualTo("Account")
            }
        }
    }

    @Test
    fun `parseSettings() should return identities`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = parser.parseSettings(inputStream)

        assertThat(results.accounts).isNotNull().all {
            hasSize(1)
            index(0).all {
                prop(Account::uuid).isEqualTo(accountUuid)
                prop(Account::identities).isNotNull()
                    .extracting(Identity::email).containsExactly("user@gmail.com")
            }
        }
    }

    @Test
    fun `parseSettings() should parse incoming server authentication type`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <incoming-server>
                    <authentication-type>CRAM_MD5</authentication-type>
                  </incoming-server>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = parser.parseSettings(inputStream)

        assertThat(results.accounts)
            .isNotNull()
            .index(0)
            .prop(Account::incoming)
            .isNotNull()
            .prop(Server::authenticationType)
            .isEqualTo("CRAM_MD5")
    }

    @Test
    fun firstNonEmptyGlobalButFirstAccountsEvenWhenEmpty() {
        val xml = """
            <k9settings format="01" version="+120">
              <global><unknown><value key="nested">hidden</value></unknown></global>
              <global><value key="x"/><value key="x">second</value></global>
              <global><value>skipped without missing key error</value></global>
              <accounts/><accounts><account uuid="00000000-0000-0000-0000-000000000001"/></accounts>
            </k9settings>
        """.trimIndent()
        val parsed = parser.parseSettings(xml.byteInputStream())
        assertThat(parsed.contentVersion).isEqualTo(120)
        assertThat(parsed.globalSettings).isEqualTo(mapOf("x" to ""))
        assertThat(parsed.accounts).hasSize(0)
    }

    @Test
    fun namelessFolderLeavesTheLegacyCursorAtItsStart() {
        val xml = """
            <k9settings xmlns="urn:ordinary-backup" format="1" version="119"><accounts>
              <account uuid="00000000-0000-0000-0000-000000000001">
                <folders><folder><folder name="admitted"><value key="k">v</value></folder></folder></folders>
              </account>
            </accounts></k9settings>
        """.trimIndent()
        val folder = parser.parseSettings(xml.byteInputStream()).accounts.single().folders?.single()
        kotlin.test.assertEquals("admitted", folder?.name)
        kotlin.test.assertEquals(mapOf("k" to "v"), folder?.settings)
    }

    @Test
    fun typedVersionErrorStillWinsBeforeAnySettingRead() {
        val xml = """<k9settings format="2"><global><value/></global></k9settings>"""
        val error = kotlin.test.assertFailsWith<SettingsImportExportException> {
            parser.parseSettings(xml.byteInputStream())
        }
        kotlin.test.assertEquals("Unsupported file format version: 2", error.cause?.message)
    }

    @Test
    fun repeatedContainerAndTextFieldsKeepLastButAccountsKeepFirst() {
        val uuid = "00000000-0000-0000-0000-000000000001"
        val xml = """
            <k9settings format="1" version="119"><accounts>
              <account uuid="invalid"><settings><value/></settings></account>
              <account uuid="$uuid">
                <name>first</name><name/>
                <incoming-server type="x"><host>old</host><host>last</host><extra/></incoming-server>
                <settings><value key="x">prior</value></settings><settings/>
                <identities><identity/><identity/></identities>
                <folders><folder/><folder name="inbox"><value key="visible">true</value></folder></folders>
              </account>
              <account uuid="$uuid"><name>ignored</name></account>
            </accounts></k9settings>
        """.trimIndent()
        val row = parser.parseSettings(xml.byteInputStream()).accounts.single()
        assertThat(row.name).isEqualTo("")
        assertThat(row.incoming?.host).isEqualTo("last")
        assertThat(row.incoming?.extras).isNull()
        assertThat(row.settings).isNull()
        assertThat(row.identities).isNotNull().hasSize(2)
        assertThat(row.folders?.single()?.settings).isEqualTo(mapOf("visible" to "true"))
    }

    @Test
    fun duplicateAccountStillValidatesBeforeDiscard() {
        val uuid = "00000000-0000-0000-0000-000000000001"
        val xml = """
            <k9settings format="1" version="1"><accounts>
              <account uuid="$uuid"/>
              <account uuid="$uuid"><settings><value/></settings></account>
            </accounts></k9settings>
        """.trimIndent()
        kotlin.test.assertFailsWith<SettingsImportExportException> { parser.parseSettings(xml.byteInputStream()) }
    }

    @Test
    fun identityOrderUsesParsedDiscoveryAndCanonicalFieldSpelling() {
        val grouped = BackupIdentityField.group(
            linkedMapOf(
                "email.-1" to "", "email.+02" to "", "email.2" to "", "email.3.trailing" to "",
                "signature.2" to "first", "signature.2.more" to "second", "signature.02" to "not canonical",
                "replyTo.-1" to "", "replyTo.3" to "no identity", "signature.+02" to "ignored",
            ),
        )
        assertThat(grouped.keys.toList()).isEqualTo(listOf("-1", "2"))
        assertThat(grouped.getValue("-1").single().key).isEqualTo("replyTo")
        assertThat(grouped.getValue("2").map { it.value }).isEqualTo(listOf("first", "second"))
    }
}
