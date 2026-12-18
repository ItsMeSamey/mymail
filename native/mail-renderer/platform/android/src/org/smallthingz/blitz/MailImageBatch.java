package org.smallthingz.blitz;

import android.graphics.Bitmap;

/** One decoder budget for all occurrences, including pictures allowed later, in a single document. */
final class MailImageBatch {
    static { ViewTree.Library.ensureLoaded(); }

    private long remaining = 8L * 1024 * 1024;
    final Picture[] pictures;
    private final int[] targetWidths;

    static final class Picture {
        final Bitmap bitmap;
        final int naturalWidth, naturalHeight;
        Picture(Bitmap bitmap, int naturalWidth, int naturalHeight) {
            this.bitmap = bitmap;
            this.naturalWidth = naturalWidth;
            this.naturalHeight = naturalHeight;
        }
    }

    MailImageBatch(EmailHtmlView.Document doc, float density, boolean fit) {
        pictures = new Picture[doc.images.length];
        targetWidths = initNative(doc, density, fit);
    }

    private static native int[] initNative(EmailHtmlView.Document doc, float density, boolean fit);

    native boolean canDecode(int id);

    boolean decode(int id, byte[] bytes) {
        return decode(id, bytes, bytes == null ? 0 : bytes.length);
    }

    boolean decode(int id, byte[] bytes, int length) {
        return decodeNative(id, bytes, length);
    }

    private native boolean decodeNative(int id, byte[] bytes, int length);
}
