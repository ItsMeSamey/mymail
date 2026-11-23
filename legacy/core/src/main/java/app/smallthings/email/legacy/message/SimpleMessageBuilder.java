package app.smallthings.email.legacy.message;


import android.content.Intent;
import androidx.annotation.VisibleForTesting;

import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.mail.BoundaryGenerator;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MessageIdGenerator;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer;


public class SimpleMessageBuilder extends MessageBuilder {

    public static SimpleMessageBuilder newInstance() {
        MessageIdGenerator messageIdGenerator = MessageIdGenerator.getInstance();
        BoundaryGenerator boundaryGenerator = BoundaryGenerator.getInstance();
        CoreResourceProvider resourceProvider = DI.get(CoreResourceProvider.class);
        GeneralSettingsManager settingsManager = DI.get(GeneralSettingsManager.class);
        final HtmlSignatureSanitizer htmlSignatureSanitizer = DI.get(HtmlSignatureSanitizer.class);
        return new SimpleMessageBuilder(messageIdGenerator, boundaryGenerator, resourceProvider, settingsManager,
            htmlSignatureSanitizer);
    }

    @VisibleForTesting
    SimpleMessageBuilder(
        MessageIdGenerator messageIdGenerator,
        BoundaryGenerator boundaryGenerator,
        CoreResourceProvider resourceProvider,
        GeneralSettingsManager settingsManager,
        HtmlSignatureSanitizer htmlSignatureSanitizer
        ) {
        super(messageIdGenerator, boundaryGenerator, resourceProvider, settingsManager, htmlSignatureSanitizer);
    }

    @Override
    protected void buildMessageInternal() {
        try {
            MimeMessage message = build();
            queueMessageBuildSuccess(message);
        } catch (MessagingException me) {
            queueMessageBuildException(me);
        }
    }

    @Override
    protected void buildMessageOnActivityResult(int requestCode, Intent data) {
        throw new UnsupportedOperationException();
    }
}
