package app.smallthings.email.legacy.view

import android.app.Activity
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation.CryptoError
import app.smallthings.email.legacy.ui.messageview.MessageCryptoPresenter
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus as Status
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.openintents.openpgp.OpenPgpDecryptionResult
import org.openintents.openpgp.OpenPgpSignatureResult
import org.openintents.openpgp.OpenPgpSignatureResult.SenderStatusResult

class ReaderSecurityDisplayTest {
    private fun result(envelope: Int, signature: OpenPgpSignatureResult?) =
        CryptoResultAnnotation.createOpenPgpResultAnnotation(
            OpenPgpDecryptionResult(envelope), signature, null, null, null, false,
        )

    @Test
    fun nestedSignatureOnlyReplacesAbsentSignatureNotEnvelope() {
        val outer = result(1, OpenPgpSignatureResult.createWithNoSignature())
        val missing = result(-1, OpenPgpSignatureResult.createWithKeyMissing(0L))
        val invalid = result(1, OpenPgpSignatureResult.createWithInvalidSignature())
        val badge = Status.fromResultAnnotation(outer.withEncapsulatedResult(missing))
        assertSame(Status.ENCRYPTED_SIGN_UNKNOWN, badge)
        assertTrue(badge.isUnknownKey)
        assertFalse(badge.hasAssociatedKey())
        assertSame(Status.ENCRYPTED_SIGN_ERROR, Status.fromResultAnnotation(invalid.withEncapsulatedResult(missing)))
        val error = CryptoResultAnnotation.createOpenPgpCanceledAnnotation()
        assertSame(Status.ENCRYPTED_UNSIGNED, Status.fromResultAnnotation(outer.withEncapsulatedResult(error)))
        assertSame(Status.DISABLED, Status.fromResultAnnotation(null))
    }

    @Test
    fun confirmedKeyIsNotConfirmationOfSender() {
        fun signed(sender: SenderStatusResult?) = OpenPgpSignatureResult.createWithValidSignature(
            OpenPgpSignatureResult.RESULT_VALID_KEY_CONFIRMED, null, 0L, null, null, sender,
        )
        val badge = Status.fromResultAnnotation(result(1, signed(SenderStatusResult.USER_ID_MISSING)))
        assertSame(Status.ENCRYPTED_SIGN_MISMATCH, badge)
        assertTrue(badge.hasAssociatedKey())
        assertFalse(badge.isUnknownKey)
        assertSame(Status.ENCRYPTED_INSECURE, Status.fromResultAnnotation(result(0, signed(null))))
        assertThrows(NullPointerException::class.java) { Status.fromResultAnnotation(result(1, signed(null))) }
        assertThrows(AssertionError::class.java) { Status.fromResultAnnotation(result(1, null)) }
        assertThrows(AssertionError::class.java) { Status.fromResultAnnotation(result(99, signed(null))) }
    }

    @Test
    fun errorsKeepTheirDistinctPanels() {
        for ((error, expected) in listOf(
            CryptoError.OPENPGP_UI_CANCELED to Status.CANCELLED,
            CryptoError.OPENPGP_SIGNED_API_ERROR to Status.UNENCRYPTED_SIGN_ERROR,
            CryptoError.OPENPGP_ENCRYPTED_API_ERROR to Status.ENCRYPTED_ERROR,
            CryptoError.OPENPGP_SIGNED_BUT_INCOMPLETE to Status.INCOMPLETE_SIGNED,
            CryptoError.OPENPGP_ENCRYPTED_BUT_INCOMPLETE to Status.INCOMPLETE_ENCRYPTED,
            CryptoError.SIGNED_BUT_UNSUPPORTED to Status.UNSUPPORTED_SIGNED,
            CryptoError.ENCRYPTED_BUT_UNSUPPORTED to Status.UNSUPPORTED_ENCRYPTED,
            CryptoError.OPENPGP_ENCRYPTED_NO_PROVIDER to Status.ENCRYPTED_NO_PROVIDER,
        )) {
            val badge = Status.fromResultAnnotation(CryptoResultAnnotation.createErrorAnnotation(error, null))
            assertSame(expected, badge)
            assertTrue(badge.isEnabled)
        }
        assertFalse(Status.LOADING.isEnabled)
        assertFalse(Status.DISABLED.isEnabled)
        assertSame(Status.Panel.MESSAGE, Status.INCOMPLETE_SIGNED.panel)
        assertSame(Status.Panel.INCOMPLETE, Status.INCOMPLETE_ENCRYPTED.panel)
        assertSame(Status.Panel.ERROR, Status.UNSUPPORTED_ENCRYPTED.panel)
        assertSame(Status.Panel.MISSING_PROVIDER, Status.ENCRYPTED_NO_PROVIDER.panel)
    }

    @Test
    fun reentrantConfigurationResumeAndActivityResultDelivery() {
        val view = mock<MessageCryptoPresenter.MessageCryptoMvpView>()
        val presenter = MessageCryptoPresenter(view)
        doAnswer { presenter.onResume(); null }.whenever(view).showCryptoConfigDialog()
        doAnswer { presenter.onResume(); null }.whenever(view).restartMessageCryptoProcessing()
        presenter.onClickConfigureProvider()
        presenter.onResume()
        presenter.onActivityResult(MessageCryptoPresenter.REQUEST_CODE_UNKNOWN_KEY, Activity.RESULT_CANCELED, null)
        verify(view).restartMessageCryptoProcessing()
        presenter.onActivityResult(MessageCryptoPresenter.REQUEST_CODE_UNKNOWN_KEY, Activity.RESULT_OK, null)
        verify(view, times(2)).restartMessageCryptoProcessing()
        presenter.onActivityResult(MessageCryptoPresenter.REQUEST_CODE_SECURITY_WARNING, Activity.RESULT_CANCELED, null)
        verify(view).redisplayMessage()
        assertThrows(IllegalStateException::class.java) { presenter.onActivityResult(0, Activity.RESULT_OK, null) }
    }
}
