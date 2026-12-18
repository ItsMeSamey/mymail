package app.smallthings.email.legacy.message;

import android.app.Activity;
import android.app.PendingIntent;

import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.core.android.testing.RobolectricTest;
import app.smallthings.email.legacy.mail.BoundaryGenerator;
import app.smallthings.email.legacy.mail.internet.MessageIdGenerator;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.logging.Log;
import net.thunderbird.components.core.logging.testing.TestLogger;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@Config(sdk = 28)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MessageBuilderRetentionTest extends RobolectricTest {
    @Before
    public void setUp() {
        Log.logger = new TestLogger();
    }

    @Test
    public void reattachBeforeWorkerCompletion_deliversToNewCallbackExactlyOnce() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback previous = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback current = mock(MessageBuilder.Callback.class);
        MimeMessage message = new MimeMessage();

        builder.detachCallback();
        builder.reattachCallback(previous);
        builder.detachCallback();
        builder.reattachCallback(current);
        builder.queueMessageBuildSuccess(message);
        builder.deliverResult();
        builder.deliverResult();

        verifyNoInteractions(previous);
        verify(current).onMessageBuildSuccess(message, true);
        verifyNoMoreInteractions(current);
    }

    @Test
    public void completedWhileDetached_deliversSynchronouslyOnReattachExactlyOnce() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback callback = mock(MessageBuilder.Callback.class);
        MimeMessage message = new MimeMessage();

        builder.detachCallback();
        builder.queueMessageBuildSuccess(message);
        builder.deliverResult();
        verifyNoInteractions(callback);
        builder.reattachCallback(callback);

        verify(callback).onMessageBuildSuccess(message, true);
        builder.deliverResult();
        verifyNoMoreInteractions(callback);
    }

    @Test
    public void repeatedPendingReattachment_preservesEventualFailureForLatestOwner() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback first = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback second = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback latest = mock(MessageBuilder.Callback.class);
        MessagingException failure = new MessagingException("Synthetic build failure");

        builder.detachCallback();
        builder.reattachCallback(first);
        builder.detachCallback();
        builder.reattachCallback(second);
        builder.detachCallback();
        builder.reattachCallback(latest);
        builder.queueMessageBuildException(failure);
        builder.deliverResult();

        verifyNoInteractions(first, second);
        verify(latest).onMessageBuildException(failure);
        verifyNoMoreInteractions(latest);
    }

    @Test
    public void successfulCallbackCanInstallANewOwnerWithoutReplayingOrClearingIt() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback first = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback next = mock(MessageBuilder.Callback.class);
        MimeMessage message = new MimeMessage();
        MessagingException failure = new MessagingException("Later synthetic failure");
        doAnswer(invocation -> {
            builder.detachCallback();
            builder.reattachCallback(next);
            return null;
        }).when(first).onMessageBuildSuccess(message, true);

        builder.queueMessageBuildSuccess(message);
        builder.reattachCallback(first);
        verifyNoInteractions(next);
        builder.queueMessageBuildException(failure);
        builder.deliverResult();

        verify(first).onMessageBuildSuccess(message, true);
        verify(next).onMessageBuildException(failure);
        verifyNoMoreInteractions(first, next);
    }

    @Test
    public void thrownFailureCallbackCannotReplayTheResult() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback first = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback next = mock(MessageBuilder.Callback.class);
        MessagingException failure = new MessagingException("Synthetic failure");
        RuntimeException callbackError = new IllegalStateException("Synthetic callback error");
        doThrow(callbackError).when(first).onMessageBuildException(failure);

        builder.queueMessageBuildException(failure);
        assertSame(callbackError, assertThrows(IllegalStateException.class, () -> builder.reattachCallback(first)));
        builder.reattachCallback(next);
        builder.deliverResult();

        verify(first).onMessageBuildException(failure);
        verifyNoMoreInteractions(first, next);
    }

    @Test
    public void pendingPromptCanCancelSynchronouslyAndRetireBothOwners() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback first = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback cancelled = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback next = mock(MessageBuilder.Callback.class);
        PendingIntent prompt = mock(PendingIntent.class);
        doAnswer(invocation -> {
            builder.onActivityResult(41, Activity.RESULT_CANCELED, null, cancelled);
            builder.reattachCallback(next);
            return null;
        }).when(first).onMessageBuildReturnPendingIntent(prompt, 41);

        builder.queueMessageBuildPendingIntent(prompt, 41);
        builder.reattachCallback(first);
        builder.deliverResult();
        verifyNoInteractions(next);
        MimeMessage message = new MimeMessage();
        builder.queueMessageBuildSuccess(message);
        builder.deliverResult();

        verify(first).onMessageBuildReturnPendingIntent(prompt, 41);
        verify(cancelled).onMessageBuildCancel();
        verify(next).onMessageBuildSuccess(message, true);
        verifyNoMoreInteractions(first, cancelled, next);
    }

    @Test
    public void cancellationSupersedesUndeliveredPayloadEvenIfOwnerThrows() {
        MessageBuilder builder = createBuilder();
        MessageBuilder.Callback cancelled = mock(MessageBuilder.Callback.class);
        MessageBuilder.Callback next = mock(MessageBuilder.Callback.class);
        IllegalStateException failure = new IllegalStateException("Synthetic callback error");
        doThrow(failure).when(cancelled).onMessageBuildCancel();

        builder.queueMessageBuildSuccess(new MimeMessage());
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
                builder.onActivityResult(41, Activity.RESULT_CANCELED, null, cancelled)));
        builder.reattachCallback(next);
        builder.deliverResult();

        verify(cancelled).onMessageBuildCancel();
        verifyNoMoreInteractions(cancelled, next);
    }

    private MessageBuilder createBuilder() {
        return new SimpleMessageBuilder(
                mock(MessageIdGenerator.class),
                mock(BoundaryGenerator.class),
                mock(CoreResourceProvider.class),
                mock(GeneralSettingsManager.class),
                html -> html
        ).setDraft(true);
    }
}
