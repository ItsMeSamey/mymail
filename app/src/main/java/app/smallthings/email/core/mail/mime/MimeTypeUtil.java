package app.smallthings.email.legacy.helper;


import java.util.Locale;

import app.smallthings.email.backend.MimeCatalogBackend;

import org.jetbrains.annotations.NotNull;


public class MimeTypeUtil {
    public static final String DEFAULT_ATTACHMENT_MIME_TYPE = "application/octet-stream";
    public static final String LegacyMail_SETTINGS_MIME_TYPE = "application/x-k9settings";

    public static boolean isDefaultMimeType(String mimeType) {
        return isSameMimeType(mimeType, DEFAULT_ATTACHMENT_MIME_TYPE);
    }

    public static String getMimeTypeByExtension(String filename) {
        String returnedType = null;
        String extension = null;

        if (filename != null && filename.lastIndexOf('.') != -1) {
            extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.US);
            returnedType = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        }
        // If the MIME type set by the user's mailer is application/octet-stream, try to figure
        // out whether there's a sane file type extension.
        if (returnedType != null && !isSameMimeType(returnedType, DEFAULT_ATTACHMENT_MIME_TYPE)) {
            return returnedType;
        } else if (extension != null) {
            String type = MimeCatalogBackend.INSTANCE.lookup(extension, false);
            if (type != null) return type;
        }

        return DEFAULT_ATTACHMENT_MIME_TYPE;
    }

    public static String getExtensionByMimeType(@NotNull String mimeType) {
        String lowerCaseMimeType = mimeType.toLowerCase(Locale.US);
        return MimeCatalogBackend.INSTANCE.lookup(lowerCaseMimeType, true);
    }

    public static boolean isSupportedImageType(String mimeType) {
        return isSameMimeType(mimeType, "image/jpeg") || isSameMimeType(mimeType, "image/png") ||
                isSameMimeType(mimeType, "image/gif") || isSameMimeType(mimeType, "image/webp");
    }

    /** Use the filename only for a declared generic part; a missing type stays unknown. */
    public static String getAttachmentType(String filename, String declared) {
        return isDefaultMimeType(declared) ? getMimeTypeByExtension(filename) : declared;
    }

    public static boolean isSameMimeType(String mimeType, String otherMimeType) {
        return mimeType != null && mimeType.equalsIgnoreCase(otherMimeType);
    }
}
