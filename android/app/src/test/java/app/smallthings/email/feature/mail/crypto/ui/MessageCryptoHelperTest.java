package app.smallthings.email.legacy.ui.crypto;


import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.IntentSender.SendIntentException;
import app.smallthings.email.legacy.autocrypt.AutocryptOperations;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mail.internet.TextBody;
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation;
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation.CryptoError;
import app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations;
import app.smallthings.email.core.android.testing.RobolectricPendingWorkRule;
import app.smallthings.email.core.android.testing.RobolectricTest;
import app.smallthings.email.legacy.logging.Log;
import net.thunderbird.components.core.logging.testing.TestLogger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.openintents.openpgp.IOpenPgpService2;
import org.openintents.openpgp.OpenPgpDecryptionResult;
import org.openintents.openpgp.OpenPgpSignatureResult;
import org.openintents.openpgp.util.OpenPgpApi;
import org.openintents.openpgp.util.OpenPgpApi.CancelableBackgroundOperation;
import org.openintents.openpgp.util.OpenPgpApi.IOpenPgpCallback;
import org.openintents.openpgp.util.OpenPgpApi.IOpenPgpSinkResultCallback;
import org.openintents.openpgp.util.OpenPgpApi.OpenPgpDataSink;
import org.openintents.openpgp.util.OpenPgpApi.OpenPgpDataSource;
import org.openintents.openpgp.util.OpenPgpServiceConnection;
import org.openintents.openpgp.util.OpenPgpServiceConnection.OnBound;
import org.robolectric.RuntimeEnvironment;

import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.bodypart;
import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.messageFromBody;
import static app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.multipart;
import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertFalse;
import static junit.framework.Assert.assertSame;
import static junit.framework.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;


@SuppressWarnings("unchecked")
public class MessageCryptoHelperTest extends RobolectricTest {
    @Rule
    public final RobolectricPendingWorkRule pendingWork = new RobolectricPendingWorkRule();

    private MessageCryptoHelper messageCryptoHelper;
    private OpenPgpApi openPgpApi;
    private OpenPgpApiFactory openPgpApiFactory;
    private Intent capturedApiIntent;
    private IOpenPgpSinkResultCallback capturedCallback;
    private MessageCryptoCallback messageCryptoCallback;
    private AutocryptOperations autocryptOperations;


    @Before
    public void setUp() {
        Log.logger = new TestLogger();
        openPgpApi = mock(OpenPgpApi.class);
        autocryptOperations = mock(AutocryptOperations.class);

        openPgpApiFactory = mock(OpenPgpApiFactory.class);
        when(openPgpApiFactory.createOpenPgpApi(any(Context.class), nullable(IOpenPgpService2.class)))
                .thenReturn(openPgpApi);

        messageCryptoHelper = new MessageCryptoHelper(RuntimeEnvironment.getApplication(), openPgpApiFactory,
                autocryptOperations, "org.example.dummy");
        messageCryptoCallback = mock(MessageCryptoCallback.class);
    }

    @Test
    public void textPlain() throws Exception {
        MimeMessage message = new MimeMessage();
        message.setUid("msguid");
        message.setHeader("Content-Type", "text/plain");

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();

        ArgumentCaptor<MessageCryptoAnnotations> captor = ArgumentCaptor.forClass(MessageCryptoAnnotations.class);
        verify(messageCryptoCallback).onCryptoOperationsFinished(captor.capture());
        MessageCryptoAnnotations annotations = captor.getValue();
        assertTrue(annotations.isEmpty());
        assertTrue(messageCryptoHelper.ownsResult(message, annotations));
        MimeMessage replacement = new MimeMessage();
        replacement.setUid("msguid");
        assertFalse(messageCryptoHelper.ownsSource(replacement));
        assertFalse(messageCryptoHelper.ownsResult(replacement, annotations));
        assertFalse(messageCryptoHelper.ownsResult(message, new MessageCryptoAnnotations()));
        verifyNoMoreInteractions(messageCryptoCallback);

        messageCryptoHelper.detachCallback();
        MessageCryptoCallback rotated = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, rotated, null, false);
        verify(rotated).onCryptoOperationsFinished(same(annotations));

        verify(autocryptOperations).hasAutocryptHeader(message);
        verifyNoMoreInteractions(autocryptOperations);
    }

    @Test
    public void textPlain_withAutocrypt() throws Exception {
        MimeMessage message = new MimeMessage();
        message.setUid("msguid");
        message.setHeader("Content-Type", "text/plain");

        when(autocryptOperations.hasAutocryptHeader(message)).thenReturn(true);
        when(autocryptOperations.addAutocryptPeerUpdateToIntentIfPresent(same(message), any(Intent.class))).thenReturn(true);


        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();


        ArgumentCaptor<MessageCryptoAnnotations> captor = ArgumentCaptor.forClass(MessageCryptoAnnotations.class);
        verify(messageCryptoCallback).onCryptoOperationsFinished(captor.capture());
        MessageCryptoAnnotations annotations = captor.getValue();
        assertTrue(annotations.isEmpty());
        verifyNoMoreInteractions(messageCryptoCallback);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(autocryptOperations).addAutocryptPeerUpdateToIntentIfPresent(same(message), intentCaptor.capture());
        verify(openPgpApi).executeApiAsync(same(intentCaptor.getValue()), same((InputStream) null),
                same((OutputStream) null), any(IOpenPgpCallback.class));
    }

    @Test
    public void multipartSigned__withNullBody__shouldReturnSignedIncomplete() throws Exception {
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/pgp-signature\"",
                        bodypart("text/plain"),
                        bodypart("application/pgp-signature")
                )
        );

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, true);
        pendingWork.idleMainLooper();

        assertPartAnnotationHasState(message, messageCryptoCallback, CryptoError.OPENPGP_SIGNED_BUT_INCOMPLETE, null,
                null, null, null);
    }

    @Test
    public void multipartEncrypted__withNullBody__shouldReturnEncryptedIncomplete() throws Exception {
        Message message = messageFromBody(
                multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                        bodypart("application/pgp-encrypted"),
                        bodypart("application/octet-stream")
                )
        );

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();

        assertPartAnnotationHasState(
                message, messageCryptoCallback, CryptoError.OPENPGP_ENCRYPTED_BUT_INCOMPLETE, null, null, null, null);
    }

    @Test
    public void multipartEncrypted__withUnknownProtocol__shouldReturnEncryptedUnsupported() throws Exception {
        Message message = messageFromBody(
                multipart("encrypted", "protocol=\"application/bad-protocol\"",
                        bodypart("application/bad-protocol", "content"),
                        bodypart("application/octet-stream", "content")
                )
        );

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();

        assertPartAnnotationHasState(message, messageCryptoCallback, CryptoError.ENCRYPTED_BUT_UNSUPPORTED, null, null,
                null, null);
    }

    @Test
    public void multipartSigned__withUnknownProtocol__shouldReturnSignedUnsupported() throws Exception {
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/bad-protocol\"",
                        bodypart("text/plain", "content"),
                        bodypart("application/bad-protocol", "content")
                )
        );

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, true);
        pendingWork.idleMainLooper();

        assertPartAnnotationHasState(message, messageCryptoCallback, CryptoError.SIGNED_BUT_UNSUPPORTED, null, null,
                null, null);
    }

    @Test
    public void multipartSigned__shouldCallOpenPgpApiAsync() throws Exception {
        BodyPart signedBodyPart = spy(bodypart("text/plain", "content"));
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/pgp-signature\"",
                        signedBodyPart,
                        bodypart("application/pgp-signature", "content")
                )
        );
        message.setFrom(Address.parse("Test <test@example.org>")[0]);

        OutputStream outputStream = mock(OutputStream.class);


        processSignedMessageAndCaptureMocks(message, signedBodyPart, outputStream);


        assertEquals(OpenPgpApi.ACTION_DECRYPT_VERIFY, capturedApiIntent.getAction());
        assertEquals("test@example.org", capturedApiIntent.getStringExtra(OpenPgpApi.EXTRA_SENDER_ADDRESS));

        verify(autocryptOperations).addAutocryptPeerUpdateToIntentIfPresent(message, capturedApiIntent);
        verifyNoMoreInteractions(autocryptOperations);
    }

    @Test
    public void multipartSigned__withSignOnlyDisabled__shouldReturnNothing() throws Exception {
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/pgp-signature\"",
                        bodypart("text/plain", "content"),
                        bodypart("application/pgp-signature", "content")
                )
        );

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();

        assertReturnsWithNoCryptoAnnotations(messageCryptoCallback);
    }

    @Test
    public void multipartSigned__withSignOnlyDisabledAndNullBody__shouldReturnNothing() throws Exception {
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/pgp-signature\"",
                        bodypart("text/plain"),
                        bodypart("application/pgp-signature")
                )
        );

        MessageCryptoCallback messageCryptoCallback = mock(MessageCryptoCallback.class);
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();

        assertReturnsWithNoCryptoAnnotations(messageCryptoCallback);
    }

    @Test
    public void multipartEncrypted__shouldCallOpenPgpApiAsync() throws Exception {
        Body encryptedBody = spy(new TextBody("encrypted data"));
        Message message = messageFromBody(
                multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                        bodypart("application/pgp-encrypted", "content"),
                        bodypart("application/octet-stream", encryptedBody)
                )
        );
        message.setFrom(Address.parse("Test <test@example.org>")[0]);

        OutputStream outputStream = mock(OutputStream.class);

        Intent resultIntent = new Intent();
        resultIntent.putExtra(OpenPgpApi.RESULT_CODE, OpenPgpApi.RESULT_CODE_SUCCESS);
        OpenPgpDecryptionResult decryptionResult = mock(OpenPgpDecryptionResult.class);
        resultIntent.putExtra(OpenPgpApi.RESULT_DECRYPTION, decryptionResult);
        OpenPgpSignatureResult signatureResult = mock(OpenPgpSignatureResult.class);
        resultIntent.putExtra(OpenPgpApi.RESULT_SIGNATURE, signatureResult);
        PendingIntent pendingIntent = mock(PendingIntent.class);
        resultIntent.putExtra(OpenPgpApi.RESULT_INTENT, pendingIntent);


        processEncryptedMessageAndCaptureMocks(message, encryptedBody, outputStream);

        MimeBodyPart decryptedPart = new MimeBodyPart(new TextBody("text"));
        capturedCallback.onReturn(resultIntent, decryptedPart);


        assertEquals(OpenPgpApi.ACTION_DECRYPT_VERIFY, capturedApiIntent.getAction());
        assertEquals("test@example.org", capturedApiIntent.getStringExtra(OpenPgpApi.EXTRA_SENDER_ADDRESS));
        assertPartAnnotationHasState(message, messageCryptoCallback, CryptoError.OPENPGP_OK, decryptedPart,
                decryptionResult, signatureResult, pendingIntent);
        verify(autocryptOperations).addAutocryptPeerUpdateToIntentIfPresent(message, capturedApiIntent);
        verifyNoMoreInteractions(autocryptOperations);
    }

    @Test
    public void providerBindFailureCompletesReaderWithAnError() throws Exception {
        TestProviderConnection provider = useTestProviderConnection();
        Message message = encryptedMessage(new TextBody("synthetic encrypted data"));

        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        verify(provider.connection).bindToService();
        doThrow(new IllegalArgumentException("service not registered")).when(provider.connection).unbindFromService();
        provider.listener.onError(new IOException("synthetic bind failure"));
        provider.listener.onBound(mock(IOpenPgpService2.class));

        assertPartAnnotationHasState(message, messageCryptoCallback,
                CryptoError.OPENPGP_ENCRYPTED_API_ERROR, null, null, null, null);
        verify(provider.connection).unbindFromService();
        verifyNoInteractions(openPgpApi);
    }

    @Test
    public void failedSignatureSetupCompletesWithOriginalSignedContent() throws Exception {
        TestProviderConnection provider = useTestProviderConnection();
        Body signatureBody = spy(new TextBody("synthetic signature"));
        doThrow(new IOException("synthetic signature read failure")).when(signatureBody).writeTo(any(OutputStream.class));
        MimeBodyPart fallback = bodypart("text/plain", "retained plain text");
        Message message = messageFromBody(
                multipart("signed", "protocol=\"application/pgp-signature\"",
                        fallback, bodypart("application/pgp-signature", signatureBody))
        );

        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, true);
        provider.listener.onBound(mock(IOpenPgpService2.class));

        assertPartAnnotationHasState(message, messageCryptoCallback,
                CryptoError.OPENPGP_SIGNED_API_ERROR, fallback, null, null, null);
        verify(provider.connection).unbindFromService();
        verifyNoInteractions(openPgpApi);
    }

    @Test
    public void cancelledBindIgnoresLateProviderCallbacks() throws Exception {
        TestProviderConnection provider = useTestProviderConnection();
        Message message = encryptedMessage(new TextBody("synthetic encrypted data"));
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);

        messageCryptoHelper.cancelIfRunning();
        messageCryptoHelper.cancelIfRunning();
        provider.listener.onBound(mock(IOpenPgpService2.class));
        provider.listener.onError(new IOException("late provider event"));

        verify(provider.connection).unbindFromService();
        verifyNoInteractions(openPgpApi, messageCryptoCallback);
    }

    @Test
    public void cancelledDecryptIgnoresLateResultAndReleasesConnectionEvenIfCancelFails() throws Exception {
        TestProviderConnection provider = useTestProviderConnection();
        CancelableBackgroundOperation operation = mock(CancelableBackgroundOperation.class);
        when(openPgpApi.executeApiAsync(any(Intent.class), any(OpenPgpDataSource.class),
                any(OpenPgpDataSink.class), any(IOpenPgpSinkResultCallback.class))).thenReturn(operation);
        doThrow(new IllegalStateException("worker unavailable")).when(operation).cancelOperation();
        Message message = encryptedMessage(new TextBody("synthetic encrypted data"));
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        provider.listener.onBound(mock(IOpenPgpService2.class));
        ArgumentCaptor<IOpenPgpSinkResultCallback> callback = ArgumentCaptor.forClass(IOpenPgpSinkResultCallback.class);
        verify(openPgpApi).executeApiAsync(any(Intent.class), any(OpenPgpDataSource.class),
                any(OpenPgpDataSink.class), callback.capture());

        messageCryptoHelper.cancelIfRunning();
        Intent lateSuccess = new Intent().putExtra(OpenPgpApi.RESULT_CODE, OpenPgpApi.RESULT_CODE_SUCCESS);
        callback.getValue().onReturn(lateSuccess, new MimeBodyPart(new TextBody("late synthetic result")));
        callback.getValue().onProgress(1, 1);
        messageCryptoHelper.cancelIfRunning();

        verify(operation).cancelOperation();
        verify(provider.connection).unbindFromService();
        verifyNoInteractions(messageCryptoCallback);
    }

    @Test
    public void missingDecryptedOutputCompletesWithErrorInsteadOfSuccessfulAnnotation() throws Exception {
        OpenPgpDecryptionResult decryptionResult = mock(OpenPgpDecryptionResult.class);
        when(decryptionResult.getResult()).thenReturn(OpenPgpDecryptionResult.RESULT_ENCRYPTED);
        Intent result = new Intent().putExtra(OpenPgpApi.RESULT_CODE, OpenPgpApi.RESULT_CODE_SUCCESS)
                .putExtra(OpenPgpApi.RESULT_DECRYPTION, decryptionResult);

        assertMalformedProviderResult(result);
    }

    @Test
    public void unknownProviderResultCompletesWithError() throws Exception {
        assertMalformedProviderResult(new Intent().putExtra(OpenPgpApi.RESULT_CODE, Integer.MAX_VALUE));
    }

    @Test
    public void requiredUserInteractionWithoutIntentCompletesWithError() throws Exception {
        assertMalformedProviderResult(new Intent().putExtra(
                OpenPgpApi.RESULT_CODE, OpenPgpApi.RESULT_CODE_USER_INTERACTION_REQUIRED));
    }

    @Test
    public void deferredPromptLaunchFailureRetiresOperationWithoutPublishingCryptoData() throws Exception {
        TestProviderConnection provider = useTestProviderConnection();
        Message message = encryptedMessage(new TextBody("synthetic encrypted data"));
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        provider.listener.onBound(mock(IOpenPgpService2.class));
        ArgumentCaptor<IOpenPgpSinkResultCallback> callback = ArgumentCaptor.forClass(IOpenPgpSinkResultCallback.class);
        verify(openPgpApi).executeApiAsync(any(Intent.class), any(OpenPgpDataSource.class),
                any(OpenPgpDataSink.class), callback.capture());
        PendingIntent pending = mock(PendingIntent.class);
        IntentSender sender = mock(IntentSender.class);
        when(pending.getIntentSender()).thenReturn(sender);
        when(messageCryptoCallback.startPendingIntentForCryptoHelper(same(sender), anyInt()))
                .thenReturn(false).thenThrow(new SendIntentException());
        Intent result = new Intent().putExtra(OpenPgpApi.RESULT_CODE, OpenPgpApi.RESULT_CODE_USER_INTERACTION_REQUIRED)
                .putExtra(OpenPgpApi.RESULT_INTENT, pending);

        callback.getValue().onReturn(result, null);
        verify(messageCryptoCallback, never()).onCryptoInteractionLaunchFailed();
        verify(provider.connection, never()).unbindFromService();
        messageCryptoHelper.resumeCryptoOperationIfNecessary();
        messageCryptoHelper.resumeCryptoOperationIfNecessary();
        callback.getValue().onReturn(result, null);

        verify(messageCryptoCallback, times(2)).startPendingIntentForCryptoHelper(same(sender), anyInt());
        verify(messageCryptoCallback).onCryptoInteractionLaunchFailed();
        verify(messageCryptoCallback, never()).onCryptoOperationsFinished(any());
        verify(provider.connection).unbindFromService();
        assertFalse(messageCryptoHelper.canProcessWithOpenPgpProvider("org.example.dummy"));
    }


    private void assertMalformedProviderResult(Intent result) throws Exception {
        TestProviderConnection provider = useTestProviderConnection();
        Message message = encryptedMessage(new TextBody("synthetic encrypted data"));
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        provider.listener.onBound(mock(IOpenPgpService2.class));
        ArgumentCaptor<IOpenPgpSinkResultCallback> callback = ArgumentCaptor.forClass(IOpenPgpSinkResultCallback.class);
        verify(openPgpApi).executeApiAsync(any(Intent.class), any(OpenPgpDataSource.class),
                any(OpenPgpDataSink.class), callback.capture());
        callback.getValue().onReturn(result, null);

        assertPartAnnotationHasState(message, messageCryptoCallback,
                CryptoError.OPENPGP_ENCRYPTED_API_ERROR, null, null, null, null);
        verify(provider.connection).unbindFromService();
    }

    private Message encryptedMessage(Body encryptedBody) throws Exception {
        return messageFromBody(
                multipart("encrypted", "protocol=\"application/pgp-encrypted\"",
                        bodypart("application/pgp-encrypted", "content"),
                        bodypart("application/octet-stream", encryptedBody))
        );
    }

    private TestProviderConnection useTestProviderConnection() {
        TestProviderConnection provider = new TestProviderConnection();
        messageCryptoHelper = new MessageCryptoHelper(RuntimeEnvironment.getApplication(), openPgpApiFactory,
                autocryptOperations, "org.example.dummy", provider);
        return provider;
    }

    private static class TestProviderConnection implements MessageCryptoHelper.ConnectionFactory {
        final OpenPgpServiceConnection connection = mock(OpenPgpServiceConnection.class);
        OnBound listener;

        @Override
        public OpenPgpServiceConnection create(Context context, String provider, OnBound listener) {
            this.listener = listener;
            return connection;
        }
    }

    private void processEncryptedMessageAndCaptureMocks(Message message, Body encryptedBody, OutputStream outputStream)
            throws Exception {
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, false);
        pendingWork.idleMainLooper();

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        ArgumentCaptor<OpenPgpDataSource> dataSourceCaptor = ArgumentCaptor.forClass(OpenPgpDataSource.class);
        ArgumentCaptor<IOpenPgpSinkResultCallback> callbackCaptor = ArgumentCaptor.forClass(IOpenPgpSinkResultCallback.class);
        verify(openPgpApi).executeApiAsync(intentCaptor.capture(), dataSourceCaptor.capture(),
                any(OpenPgpDataSink.class), callbackCaptor.capture());

        capturedApiIntent = intentCaptor.getValue();
        capturedCallback = callbackCaptor.getValue();

        OpenPgpDataSource dataSource = dataSourceCaptor.getValue();
        dataSource.writeTo(outputStream);
        verify(encryptedBody).writeTo(outputStream);
    }

    private void processSignedMessageAndCaptureMocks(Message message, BodyPart signedBodyPart,
            OutputStream outputStream) throws Exception {
        messageCryptoHelper.asyncStartOrResumeProcessingMessage(message, messageCryptoCallback, null, true);
        pendingWork.idleMainLooper();

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        ArgumentCaptor<OpenPgpDataSource> dataSourceCaptor = ArgumentCaptor.forClass(OpenPgpDataSource.class);
        ArgumentCaptor<IOpenPgpSinkResultCallback> callbackCaptor = ArgumentCaptor.forClass(IOpenPgpSinkResultCallback.class);
        verify(openPgpApi).executeApiAsync(intentCaptor.capture(), dataSourceCaptor.capture(),
                callbackCaptor.capture());

        capturedApiIntent = intentCaptor.getValue();
        capturedCallback = callbackCaptor.getValue();

        OpenPgpDataSource dataSource = dataSourceCaptor.getValue();
        dataSource.writeTo(outputStream);
        verify(signedBodyPart).writeTo(outputStream);
    }

    private void assertReturnsWithNoCryptoAnnotations(MessageCryptoCallback messageCryptoCallback) {
        ArgumentCaptor<MessageCryptoAnnotations> captor = ArgumentCaptor.forClass(MessageCryptoAnnotations.class);
        verify(messageCryptoCallback).onCryptoOperationsFinished(captor.capture());
        verifyNoMoreInteractions(messageCryptoCallback);

        MessageCryptoAnnotations annotations = captor.getValue();
        assertTrue(annotations.isEmpty());
    }

    private void assertPartAnnotationHasState(Message message, MessageCryptoCallback messageCryptoCallback,
            CryptoError cryptoErrorState, MimeBodyPart replacementPart, OpenPgpDecryptionResult openPgpDecryptionResult,
            OpenPgpSignatureResult openPgpSignatureResult, PendingIntent openPgpPendingIntent) {
        ArgumentCaptor<MessageCryptoAnnotations> captor = ArgumentCaptor.forClass(MessageCryptoAnnotations.class);
        verify(messageCryptoCallback).onCryptoOperationsFinished(captor.capture());
        MessageCryptoAnnotations annotations = captor.getValue();
        CryptoResultAnnotation cryptoResultAnnotation = annotations.get(message);
        assertEquals(cryptoErrorState, cryptoResultAnnotation.getErrorType());
        if (replacementPart != null) {
            assertSame(replacementPart, cryptoResultAnnotation.getReplacementData());
        }
        assertSame(openPgpDecryptionResult, cryptoResultAnnotation.getOpenPgpDecryptionResult());
        assertSame(openPgpSignatureResult, cryptoResultAnnotation.getOpenPgpSignatureResult());
        assertSame(openPgpPendingIntent, cryptoResultAnnotation.getOpenPgpPendingIntent());
        verifyNoMoreInteractions(messageCryptoCallback);
    }

}
