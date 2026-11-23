package app.smallthings.email.legacy.preferences

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.extracting
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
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
            "hideTimeZone" to Settings.versions(Settings.V(32, Settings.BooleanSetting(false))),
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
}
