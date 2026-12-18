package app.smallthings.email.legacy.message.extractors;


import androidx.annotation.NonNull;

import app.smallthings.email.compat.legacy.message.extractors.PreviewResult;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Part;

import app.smallthings.email.legacy.logging.Log;


public class MessagePreviewCreator {
    private static final String TAG = "MessagePreviewCreator";

    private final TextPartFinder textPartFinder;
    private final PreviewTextExtractor previewTextExtractor;


    MessagePreviewCreator(TextPartFinder textPartFinder, PreviewTextExtractor previewTextExtractor) {
        this.textPartFinder = textPartFinder;
        this.previewTextExtractor = previewTextExtractor;
    }

    public static MessagePreviewCreator newInstance() {
        TextPartFinder textPartFinder = new TextPartFinder();
        PreviewTextExtractor previewTextExtractor = new PreviewTextExtractor();
        return new MessagePreviewCreator(textPartFinder, previewTextExtractor);
    }

    public PreviewResult createPreview(@NonNull Message message) {
        Part textPart = textPartFinder.findFirstTextPart(message);
        if (textPart == null || hasEmptyBody(textPart)) {
            return PreviewResult.none();
        }

        try {
            String previewText = previewTextExtractor.extractPreview(textPart);
            if (previewText == null) {
                Log.w(TAG, "Failed to extract preview text");
                return PreviewResult.error();
            }
            return PreviewResult.text(previewText);
        } catch (Exception e) {
            Log.e(TAG, "Unexpected error while trying to extract preview text");
            return PreviewResult.error();
        }
    }

    private boolean hasEmptyBody(Part textPart) {
        return textPart.getBody() == null;
    }
}
