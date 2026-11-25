package app.smallthings.email.compat.feature.migration.qrcode.settings

import androidx.core.net.toUri
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.QrCodeSettingsWriter

import app.smallthings.email.compat.feature.migration.qrcode.domain.entity.AccountData
import app.smallthings.email.compat.feature.migration.qrcode.domain.entity.AccountData.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.common.mail.toUserEmailAddress
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class XmlSettingWriterTest {
    private val xmlSettingsWriter = XmlSettingWriter(
        uuidGenerator = { "test-uuid" },
        featureFlagProvider = FakeFeatureFlagProvider(),
    )

    @Test
    fun `XML should match expected output`() {
        val buffer = Buffer()
        val accounts = listOf(ACCOUNT)

        buffer.outputStream().use { outputStream ->
            xmlSettingsWriter.writeSettings(outputStream, accounts)
        }

        val xmlString = buffer.readUtf8().normalizeLineBreaks()
        assertThat(xmlString).isEqualTo(EXPECTED_OUTPUT)
    }

    @Test
    fun `XML should match expected output for POP3`() {
        val buffer = Buffer()
        val accounts = listOf(POP3ACCOUNT)

        buffer.outputStream().use { outputStream ->
            xmlSettingsWriter.writeSettings(outputStream, accounts)
        }

        val xmlString = buffer.readUtf8().normalizeLineBreaks()
        assertThat(xmlString).isEqualTo(EXPECTED_POP3_OUTPUT)
    }

    @Test
    fun `writing new handoff leaves prior URI readable and release deletes only that URI`() {
        val context = RuntimeEnvironment.getApplication()
        val writer = QrCodeSettingsWriter(context, xmlSettingsWriter)
        val first = writer.write(listOf(ACCOUNT))
        val second = writer.write(listOf(POP3ACCOUNT))
        assertThat(first).isNotEqualTo(second)

        val resolver = context.contentResolver
        releaseQrCodeSettingsFile(context, "content://external.example${first.encodedPath}".toUri())
        assertThat(resolver.openInputStream(first)?.bufferedReader()?.use { it.readText().normalizeLineBreaks() })
            .isEqualTo(EXPECTED_OUTPUT)
        assertThat(resolver.openInputStream(second)?.bufferedReader()?.use { it.readText().normalizeLineBreaks() })
            .isEqualTo(EXPECTED_POP3_OUTPUT)

        releaseQrCodeSettingsFile(context, first)
        assertThat(runCatching { resolver.openInputStream(first)?.close() }.isFailure).isTrue()
        assertThat(resolver.openInputStream(second)?.bufferedReader()?.use { it.readText().normalizeLineBreaks() })
            .isEqualTo(EXPECTED_POP3_OUTPUT)
        releaseQrCodeSettingsFile(context, second)
    }

    private fun String.normalizeLineBreaks() = replace("\r\n", "\n")

    companion object {
        private val ACCOUNT = AccountData.Account(
            accountName = "Account name",
            deletePolicy = DeletePolicy.ON_DELETE,
            incomingServer = AccountData.IncomingServer(
                protocol = AccountData.IncomingServerProtocol.Imap,
                hostname = "imap.domain.example".toHostname(),
                port = 993.toPort(),
                connectionSecurity = ConnectionSecurity.Tls,
                authenticationType = AccountData.AuthenticationType.PasswordCleartext,
                username = "user@domain.example",
                password = "password",
            ),
            outgoingServerGroups = listOf(
                AccountData.OutgoingServerGroup(
                    outgoingServer = AccountData.OutgoingServer(
                        protocol = AccountData.OutgoingServerProtocol.Smtp,
                        hostname = "smtp.domain.example".toHostname(),
                        port = 465.toPort(),
                        connectionSecurity = ConnectionSecurity.Tls,
                        authenticationType = AccountData.AuthenticationType.PasswordCleartext,
                        username = "user@domain.example",
                        password = "password",
                    ),
                    identities = listOf(
                        AccountData.Identity(
                            emailAddress = "user@domain.example".toUserEmailAddress(),
                            displayName = "Firstname Lastname",
                        ),
                    ),
                ),
            ),
        )

        private val POP3ACCOUNT = AccountData.Account(
            accountName = "Account name",
            deletePolicy = DeletePolicy.ON_DELETE,
            incomingServer = AccountData.IncomingServer(
                protocol = AccountData.IncomingServerProtocol.Pop3,
                hostname = "pop.domain.example".toHostname(),
                port = 993.toPort(),
                connectionSecurity = ConnectionSecurity.Tls,
                authenticationType = AccountData.AuthenticationType.PasswordCleartext,
                username = "user@domain.example",
                password = "password",
            ),
            outgoingServerGroups = listOf(
                AccountData.OutgoingServerGroup(
                    outgoingServer = AccountData.OutgoingServer(
                        protocol = AccountData.OutgoingServerProtocol.Smtp,
                        hostname = "smtp.domain.example".toHostname(),
                        port = 465.toPort(),
                        connectionSecurity = ConnectionSecurity.Tls,
                        authenticationType = AccountData.AuthenticationType.PasswordCleartext,
                        username = "user@domain.example",
                        password = "password",
                    ),
                    identities = listOf(
                        AccountData.Identity(
                            emailAddress = "user@domain.example".toUserEmailAddress(),
                            displayName = "Firstname Lastname",
                        ),
                    ),
                ),
            ),
        )

        private val EXPECTED_OUTPUT =
            """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <k9settings version="99" format="1">
              <accounts>
                <account uuid="test-uuid">
                  <name>Account name</name>
                  <settings>
                    <value key="deletePolicy">DELETE</value>
                  </settings>
                  <incoming-server type="IMAP">
                    <host>imap.domain.example</host>
                    <port>993</port>
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <authentication-type>PLAIN</authentication-type>
                    <username>user@domain.example</username>
                    <password>password</password>
                  </incoming-server>
                  <outgoing-server type="SMTP">
                    <host>smtp.domain.example</host>
                    <port>465</port>
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <authentication-type>PLAIN</authentication-type>
                    <username>user@domain.example</username>
                    <password>password</password>
                  </outgoing-server>
                  <identities>
                    <identity>
                      <name>Firstname Lastname</name>
                      <email>user@domain.example</email>
                    </identity>
                  </identities>
                  <folders>
                    <folder name="INBOX">
                      <value key="inTopGroup">false</value>
                      <value key="syncEnabled">true</value>
                      <value key="visible">true</value>
                      <value key="notificationsEnabled">true</value>
                      <value key="pushEnabled">true</value>
                    </folder>
                  </folders>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent()

        private val EXPECTED_POP3_OUTPUT =
            """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <k9settings version="99" format="1">
              <accounts>
                <account uuid="test-uuid">
                  <name>Account name</name>
                  <settings>
                    <value key="deletePolicy">DELETE</value>
                  </settings>
                  <incoming-server type="POP3">
                    <host>pop.domain.example</host>
                    <port>993</port>
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <authentication-type>PLAIN</authentication-type>
                    <username>user@domain.example</username>
                    <password>password</password>
                  </incoming-server>
                  <outgoing-server type="SMTP">
                    <host>smtp.domain.example</host>
                    <port>465</port>
                    <connection-security>SSL_TLS_REQUIRED</connection-security>
                    <authentication-type>PLAIN</authentication-type>
                    <username>user@domain.example</username>
                    <password>password</password>
                  </outgoing-server>
                  <identities>
                    <identity>
                      <name>Firstname Lastname</name>
                      <email>user@domain.example</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent()
    }
}

private class FakeFeatureFlagProvider : FeatureFlagProvider {
    // Disabled as the test is primarily concerned with the XML based UI
    override fun provide(key: FeatureFlagKey): FeatureFlagResult = FeatureFlagResult.Enabled
}
