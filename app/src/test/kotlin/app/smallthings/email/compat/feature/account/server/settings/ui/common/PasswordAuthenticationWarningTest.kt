package app.smallthings.email.compat.feature.account.server.settings.ui.common

import app.smallthings.email.feature.account.server.settings.ui.common.AuthenticationError
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class PasswordAuthenticationWarningTest {
    @Test
    fun repeatedFailureKeepsOriginalExpiry() = runTest {
        val values = mutableListOf<AuthenticationError?>()
        val warning = PasswordAuthenticationWarning(this) { values += it }
        warning.show(AuthenticationError.Failed)
        advanceTimeBy(4_000)
        warning.show(AuthenticationError.Failed)
        advanceTimeBy(1_000)
        runCurrent()
        assertThat(values).isEqualTo(listOf(AuthenticationError.Failed, null))
    }

    @Test
    fun differentFailureGetsItsOwnLifetime() = runTest {
        val values = mutableListOf<AuthenticationError?>()
        val warning = PasswordAuthenticationWarning(this) { values += it }
        warning.show(AuthenticationError.Failed)
        advanceTimeBy(4_000)
        warning.show(AuthenticationError.NotAvailable)
        advanceTimeBy(1_000)
        runCurrent()
        assertThat(values).isEqualTo(listOf(AuthenticationError.Failed, AuthenticationError.NotAvailable))
        advanceTimeBy(4_000)
        runCurrent()
        assertThat(values).isEqualTo(listOf(AuthenticationError.Failed, AuthenticationError.NotAvailable, null))
    }

    @Test
    fun disposalCancelsExpiryAndAllowsAReattachedForm() = runTest {
        val values = mutableListOf<AuthenticationError?>()
        val warning = PasswordAuthenticationWarning(this) { values += it }
        warning.show(AuthenticationError.Failed)
        warning.reset()
        advanceUntilIdle()
        assertThat(values).isEqualTo(listOf(AuthenticationError.Failed, null))
        warning.show(AuthenticationError.NotAvailable)
        advanceUntilIdle()
        assertThat(values).isEqualTo(listOf(
            AuthenticationError.Failed, null, AuthenticationError.NotAvailable, null,
        ))
    }

    @Test
    fun synchronousRetirementFromWarningCallbackDoesNotLeaveATimer() = runTest {
        val values = mutableListOf<AuthenticationError?>()
        lateinit var warning: PasswordAuthenticationWarning
        warning = PasswordAuthenticationWarning(this) {
            values += it
            if (it != null) warning.reset()
        }
        warning.show(AuthenticationError.Failed)
        advanceUntilIdle()
        assertThat(values).isEqualTo(listOf(AuthenticationError.Failed, null))
    }
}
