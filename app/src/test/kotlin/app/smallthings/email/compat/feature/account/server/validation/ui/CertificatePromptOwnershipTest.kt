package app.smallthings.email.compat.feature.account.server.validation.ui

import app.smallthings.email.compat.feature.account.server.certificate.data.InMemoryServerCertificateErrorRepository
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract.UseCase
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.FormattedServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Event
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.io.IOException
import java.security.cert.X509Certificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
class CertificatePromptOwnershipTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun replacementPromptsKeepTheirOwnDisplayedAndTrustedCertificate() = runTest(dispatcher) {
        val first = ServerCertificateError("first.example.invalid", 993, listOf(mock<X509Certificate>()))
        val second = ServerCertificateError("second.example.invalid", 465, listOf(mock<X509Certificate>()))
        val foreign = ServerCertificateError("other.example.invalid", 587, listOf(mock<X509Certificate>()))
        val repository = InMemoryServerCertificateErrorRepository(foreign)
        val displayed = mutableListOf<ServerCertificateError>()
        val trusted = mutableListOf<Triple<String, Int, X509Certificate?>>()
        val formatter = UseCase.FormatServerCertificateError {
            displayed += it
            mock<FormattedServerCertificateError>()
        }
        val persist = UseCase.AddServerCertificateException { host, port, certificate ->
            trusted += Triple(host, port, certificate)
        }

        val oldPrompt = ServerCertificateErrorViewModel(repository, persist, formatter, promptError = first)
        oldPrompt.event(Event.OnCertificateAcceptedClicked)
        advanceUntilIdle()
        val replacement = ServerCertificateErrorViewModel(repository, persist, formatter, promptError = second)
        replacement.event(Event.OnCertificateAcceptedClicked)
        replacement.event(Event.OnCertificateAcceptedClicked)
        advanceUntilIdle()

        assertEquals(listOf(first, second), displayed)
        assertEquals(
            listOf(
                Triple(first.hostname, first.port, first.certificateChain.single()),
                Triple(second.hostname, second.port, second.certificateChain.single()),
            ),
            trusted,
        )
        assertEquals(foreign, repository.getCertificateError())
    }

    @Test
    fun persistenceFailureKeepsPromptAndRetryUsesSameCertificate() = runTest(dispatcher) {
        val leaf = mock<X509Certificate>()
        val target = ServerCertificateError("fixture.example.invalid", 993, listOf(leaf))
        val writes = mutableListOf<Triple<String, Int, X509Certificate?>>()
        val repository = InMemoryServerCertificateErrorRepository(target)
        val subject = ServerCertificateErrorViewModel(
            repository,
            UseCase.AddServerCertificateException { host, port, certificate ->
                writes += Triple(host, port, certificate)
                if (writes.size == 1) throw IOException("Synthetic disk error")
            },
            UseCase.FormatServerCertificateError { mock<FormattedServerCertificateError>() },
            promptError = target,
        )
        subject.event(Event.OnCertificateAcceptedClicked)
        advanceUntilIdle()

        assertEquals(true, subject.state.value.hasCertificateSaveError)
        assertEquals(false, subject.state.value.isSavingCertificate)
        assertEquals(target, repository.getCertificateError())

        subject.event(Event.OnCertificateAcceptedClicked)
        advanceUntilIdle()
        assertEquals(false, subject.state.value.hasCertificateSaveError)
        assertEquals(null, repository.getCertificateError())
        assertEquals(List(2) { Triple(target.hostname, target.port, leaf) }, writes)
    }
}

class ServerValidationStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                serverSettings = null,
                isSuccess = false,
                error = null,
                isLoading = false,
            ),
        )
    }
}
