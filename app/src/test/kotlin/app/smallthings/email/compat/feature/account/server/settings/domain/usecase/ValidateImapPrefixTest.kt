package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateImapPrefixError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePasswordError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidatePortError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateServerError
import app.smallthings.email.compat.feature.account.server.settings.domain.ValidateUsernameError
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.legacy.mail.AuthType
import assertk.Assert
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test

class ValidateImapPrefixTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthType.PLAIN,
        server = "mail.example", port = 993L, username = "fixture", password = "fixture", prefix = value,
    )

    @Test
    fun `should success when imap prefix is set`() {
        val result = validate("imap")

        assertThat(result.valid).isTrue()
        assertThat(result.imapPrefix).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when imap prefix is empty`() {
        val result = validate("")

        assertThat(result.valid).isTrue()
        assertThat(result.imapPrefix).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when imap prefix is blank`() {
        val result = validate(" ")

        assertThat(result.valid).isFalse()
        assertThat(result.imapPrefix).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateImapPrefixError.BlankImapPrefix>()
    }
}

class ValidatePasswordTest {

    @Test
    fun `should succeed when password is set`() {
        val result = ServerFormNative.validatePassword("password")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when password is empty`() {
        val result = ServerFormNative.validatePassword("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun `should fail when password is blank`() {
        val result = ServerFormNative.validatePassword(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePasswordError.EmptyPassword>()
    }

    @Test
    fun boundarySpacesAndTabsAreValid() {
        assertThat(ServerFormNative.validatePassword(" \tsynthetic password\t ")).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun lineBreaksAreRejectedAtAnyPosition() {
        val passwords = listOf(
            "\r", "\n", " \r\n\t", "\rsynthetic", "synthetic\n", "syn\rthetic", "syn\nthetic", "synthetic\r\n",
        )
        for (password in passwords) {
            assertThat(ServerFormNative.validatePassword(password)).isInstanceOf<Outcome.Failure<ValidationError>>()
                .prop(Outcome.Failure<ValidationError>::error)
                .isInstanceOf<ValidatePasswordError.ContainsLineBreak>()
        }
    }
}

class ValidatePortTest {

    private fun validate(value: Long?) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthType.PLAIN,
        server = "mail.example", port = value, username = "fixture", password = "fixture", prefix = "",
    ).port

    @Test
    fun `should succeed when port is set`() {
        val result = validate(123L)

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when port is negative`() {
        val result = validate(-1L)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.InvalidPort>()
    }

    @Test
    fun `should fail when port is zero`() {
        val result = validate(0)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.InvalidPort>()
    }

    @Test
    fun `should fail when port exceeds maximum`() {
        val result = validate(65536L)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.InvalidPort>()
    }

    @Test
    fun `should fail when port is null`() {
        val result = validate(null)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidatePortError.EmptyPort>()
    }
}

/**
 * Test data copied from Email Desktop `mailnews/base/test/unit/test_hostnameUtils.js`
 */
class ValidateServerTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthType.PLAIN,
        server = value, port = 993L, username = "fixture", password = "fixture", prefix = "",
    ).server

    @Test
    fun `should fail when server is empty or blank`() {
        assertThat(validate("")).isFailureEmptyServer()
        assertThat(validate(" ")).isFailureEmptyServer()
    }

    @Test
    fun `should succeed when server is valid IPv4 address`() {
        assertThat(validate("1.2.3.4")).isSuccess()
        assertThat(validate("123.245.111.222")).isSuccess()
        assertThat(validate("255.255.255.255")).isSuccess()
        assertThat(validate("1.2.0.4")).isSuccess()
        assertThat(validate("1.2.3.4")).isSuccess()
        assertThat(validate("127.1.2.3")).isSuccess()
        assertThat(validate("10.1.2.3")).isSuccess()
        assertThat(validate("192.168.2.3")).isSuccess()
    }

    @Test
    fun `should succeed when server is valid IPv6 address`() {
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:0370:7334")).isSuccess()
        assertThat(validate("2001:db8:85a3:0:0:8a2e:370:7334")).isSuccess()
        assertThat(validate("2001:db8:85a3::8a2e:370:7334")).isSuccess()
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:0370::")).isSuccess()
        assertThat(validate("::ffff:c000:0280")).isSuccess()
        assertThat(validate("::ffff:192.0.2.128")).isSuccess()
        assertThat(validate("2001:db8::1")).isSuccess()
        assertThat(validate("2001:DB8::1")).isSuccess()
        assertThat(validate("1:2:3:4:5:6:7:8")).isSuccess()
        assertThat(validate("::1")).isSuccess()
        assertThat(validate("::0000:0000:1")).isSuccess()
    }

    @Test
    fun `should succeed when server is valid domain`() {
        assertThat(validate("localhost")).isSuccess()
        assertThat(validate("some-server")).isSuccess()
        assertThat(validate("server.company.other")).isSuccess()
        assertThat(validate("server.comp-any.other")).isSuccess()
        assertThat(validate("server.123.other")).isSuccess()
        assertThat(validate("1server.123.other")).isSuccess()
        assertThat(validate("1.2.3.4.5")).isSuccess()
        assertThat(validate("very.log.sub.domain.name.other")).isSuccess()
        assertThat(validate("1234567890")).isSuccess()
        assertThat(validate("1234567890.")).isSuccess()
        assertThat(validate("server.company.other.")).isSuccess()
    }

    @Test
    fun `should fail when server is invalid IPv4 address`() {
        assertThat(validate(".1.2.3")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("1.2..123")).isFailureInvalidDomainOrIpAddress()
    }

    @Test
    fun `should fail when server is invalid IPv6 address`() {
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:0370:")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate(":1:2:3:4:5:6:7")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("1:2:3:4:5:6:7:")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("1:2:3:4:5:6:7::8")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("::1:2:3:4:5:6:7:8")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("1:2:3:4:5:6:7:8::")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("1:2:3:4:5:6:7:8::9")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("::")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:0370:73346")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:0370:7334:1")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:0370:7334x")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:8a2e:03707334")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000x8a2e:0370:7334")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:::1")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:0000:some:junk")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("2001:0db8:85a3:0000:0000:0000::192.0.2.359")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("some::junk")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("some_junk")).isFailureInvalidDomainOrIpAddress()
    }

    @Test
    fun `should fail when server is invalid domain`() {
        assertThat(validate("server.badcompany!.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("server._badcompany.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("server.bad_company.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("server.badcompany-.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("server.bad company.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("server.b…dcompany.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate(".server.badcompany.invalid")).isFailureInvalidDomainOrIpAddress()
        assertThat(validate("make-this-a-long-host-name-component-that-is-over-63-characters-long.invalid"))
            .isFailureInvalidDomainOrIpAddress()

        val domain =
            "append-strings-to-make-this-a-too-long-host-name.that-is-really-over-255-characters-long.invalid." +
                "append-strings-to-make-this-a-too-long-host-name.that-is-really-over-255-characters-long.invalid." +
                "append-strings-to-make-this-a-too-long-host-name.that-is-really-over-255-characters-long.invalid." +
                "append-strings-to-make-this-a-too-long-host-name.that-is-really-over-255-characters-long.invalid"

        assertThat(validate(domain)).isFailureInvalidDomainOrIpAddress()
    }

    private fun Assert<ValidationOutcome>.isSuccess() = isInstanceOf<Outcome.Success<Unit>>()

    private fun Assert<ValidationOutcome>.isFailureEmptyServer() =
        isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf(ValidateServerError.EmptyServer::class)

    private fun Assert<ValidationOutcome>.isFailureInvalidDomainOrIpAddress() =
        isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf(ValidateServerError.InvalidHostnameOrIpAddress::class)
}

class ValidateUsernameTest {

    private fun validate(value: String) = ServerFormNative.validate(
        ServerProtocol.Imap, AuthType.PLAIN,
        server = "mail.example", port = 993L, username = value, password = "fixture", prefix = "",
    ).username

    @Test
    fun `should succeed when username is set`() {
        val result = validate("username")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when username is empty`() {
        val result = validate("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateUsernameError.EmptyUsername>()
    }

    @Test
    fun `should fail when username is blank`() {
        val result = validate(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateUsernameError.EmptyUsername>()
    }
}
