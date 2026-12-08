package app.smallthings.email.compat.legacy.message.extractors;


import androidx.annotation.NonNull;


public class PreviewResult {
    private final PreviewType previewType;
    private final String previewText;


    private PreviewResult(PreviewType previewType, String previewText) {
        this.previewType = previewType;
        this.previewText = previewText;
    }

    public static PreviewResult text(@NonNull String previewText) {
        return new PreviewResult(PreviewType.TEXT, previewText);
    }

    public static PreviewResult encrypted() {
        return new PreviewResult(PreviewType.ENCRYPTED, null);
    }

    public static PreviewResult none() {
        return new PreviewResult(PreviewType.NONE, null);
    }

    public static PreviewResult error() {
        return new PreviewResult(PreviewType.ERROR, null);
    }

    public PreviewType getPreviewType() {
        return previewType;
    }

    public boolean isPreviewTextAvailable() {
        return previewType == PreviewType.TEXT;
    }

    public String getPreviewText() {
        if (!isPreviewTextAvailable()) {
            throw new IllegalStateException("Preview is not available");
        }

        return previewText;
    }


    public enum PreviewType {
        NONE("none"), TEXT("text"), ENCRYPTED("encrypted"), ERROR("error");

        public final String databaseValue;
        private static final PreviewType[] STORED = values();

        PreviewType(String databaseValue) {
            this.databaseValue = databaseValue;
        }

        /** Unknown or incomplete cached metadata cannot make stale text visible. */
        public static PreviewType fromDatabaseValue(String value) {
            for (PreviewType type : STORED) {
                if (type.databaseValue.equals(value)) return type;
            }
            return ERROR;
        }
    }
}
