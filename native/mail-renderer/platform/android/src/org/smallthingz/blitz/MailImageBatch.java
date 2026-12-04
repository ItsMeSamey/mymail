package org.smallthingz.blitz;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Looper;
import org.smallthingz.blitz.ViewTree.Element;

/** One decoder budget for all occurrences, including pictures allowed later, in a single document. */
final class MailImageBatch {
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 4L * 1024 * 1024;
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
        targetWidths = new int[pictures.length];
        int width = fit ? doc.widthPx : Math.max(doc.widthPx, Math.min(65535, Math.round(doc.fixedWidthCss * density)));
        if (pictures.length > 1 && doc.body != null) collectWidths(doc.body, Math.max(1, width), density);
    }

    private void collectWidths(Element node, int viewport, float density) {
        int id = node.image;
        if (id != 0 && node.style.width != 0 && node.style.height != 0) {
            float css = node.style.width;
            int width = css > 0 && Float.isFinite(css) ? Math.min(viewport, Math.max(1, Math.round(css * density))) : viewport;
            targetWidths[id] = Math.max(targetWidths[id], width);
        }
        for (Object child : node.children) {
            if (child instanceof Element) collectWidths((Element) child, viewport, density);
        }
    }

    boolean canDecode(int id) {
        return targetWidths[id] != 0 && remaining != 0;
    }

    boolean decode(int id, byte[] bytes) {
        return decode(id, bytes, bytes == null ? 0 : bytes.length);
    }

    boolean decode(int id, byte[] bytes, int length) {
        if (!canDecode(id) || bytes == null || length <= 0 || length > MAX_IMAGE_BYTES || length > bytes.length ||
                Thread.currentThread().isInterrupted()) return false;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Mail image decoding requires a worker thread");
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, length, options);
        int width = options.outWidth, height = options.outHeight;
        if (width <= 0 || height <= 0) return false;
        long cap = Math.min(MAX_IMAGE_PIXELS, remaining);
        int sample = 1;
        while ((((long) width + sample - 1) / sample) * (((long) height + sample - 1) / sample) > cap ||
                (long) width / (2L * sample) >= targetWidths[id]) {
            if (sample >= (1 << 30)) return false;
            sample *= 2;
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        Bitmap image = BitmapFactory.decodeByteArray(bytes, 0, length, options);
        if (image == null) return false;
        long pixels = (long) image.getWidth() * image.getHeight();
        if (pixels > remaining || Thread.currentThread().isInterrupted()) {
            image.recycle();
            return false;
        }
        pictures[id] = new Picture(image, width, height);
        remaining -= pixels;
        return true;
    }
}
