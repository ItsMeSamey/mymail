package app.smallthings.email.compat.feature.account.server.certificate.ui

import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.FormattedServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateProperties
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import okio.ByteString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayedCertificateTest {
    @Test fun acceptanceRequiresTheCurrentAdvancedPromptAndAnIdleSave() {
        val certificate = FormattedServerCertificateError("fixture.invalid", ServerCertificateProperties(
            emptyList(), "", "", "subject", "issuer", ByteString.EMPTY, ByteString.EMPTY, ByteString.EMPTY,
        ))
        val summary = State(certificateError = certificate)
        val advanced = summary.copy(isShowServerCertificate = true)
        assertFalse(summary.canAcceptDisplayedCertificate(summary))
        assertFalse(advanced.canAcceptDisplayedCertificate(summary))
        assertFalse(summary.canAcceptDisplayedCertificate(advanced))
        assertFalse(advanced.canAcceptDisplayedCertificate(null))
        assertFalse(advanced.copy(certificateError = null).canAcceptDisplayedCertificate(advanced))
        assertFalse(advanced.copy(certificateError = certificate.copy(hostname = "replacement.invalid"))
            .canAcceptDisplayedCertificate(advanced))
        assertFalse(advanced.copy(isSavingCertificate = true).canAcceptDisplayedCertificate(advanced))
        assertTrue(advanced.canAcceptDisplayedCertificate(advanced))
        val retry = advanced.copy(hasCertificateSaveError = true)
        assertTrue(retry.canAcceptDisplayedCertificate(retry))
    }
}
