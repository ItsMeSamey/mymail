package org.smallthingz.blitz;

/** WCAG comparison after alpha compositing against an opaque backing. */
public final class ReaderTextContrast {
    private static final boolean NATIVE_AVAILABLE = loadNative();

    private ReaderTextContrast() {}

    private static boolean loadNative() {
        try {
            ViewTree.Library.ensureLoaded();
            // Older renderer libraries load successfully but do not export these methods.
            nativeOver(0, 0);
            nativeForeground(0, 0);
            nativeReaderCanvas("");
            return true;
        } catch (LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    public static int over(int color, int backing) {
        return NATIVE_AVAILABLE ? nativeOver(color, backing) : Fallback.over(color, backing);
    }

    public static int foreground(int ink, int backing) {
        return NATIVE_AVAILABLE ? nativeForeground(ink, backing) : Fallback.foreground(ink, backing);
    }

    static int readerCanvas(String html) {
        return NATIVE_AVAILABLE ? nativeReaderCanvas(html) : Fallback.readerCanvas(html);
    }

    private static native int nativeOver(int color, int backing);
    private static native int nativeForeground(int ink, int backing);
    private static native int nativeReaderCanvas(String html);

    // Keep the original contrast and canvas behavior when the Android renderer is unavailable.
    private static final class Fallback {
        private static final double[] LINEAR = new double[256];
        static {
            for (int i = 0; i < 256; i++) {
                double v = i / 255.0;
                LINEAR[i] = v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4);
            }
        }
        static int over(int color, int backing) {
            int alpha = color >>> 24;
            return alpha == 0 ? backing : alpha == 255 ? color : blend(backing, color, alpha);
        }
        private static int blend(int from, int to, int weight) {
            int result = 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int a = (from >>> shift) & 255, b = (to >>> shift) & 255;
                result |= ((a * (255 - weight) + b * weight + 127) / 255) << shift;
            }
            return result;
        }
        private static double luminance(int c) {
            return .2126 * LINEAR[(c >>> 16) & 255] + .7152 * LINEAR[(c >>> 8) & 255] + .0722 * LINEAR[c & 255];
        }
        private static double ratio(double a, double b) {
            return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
        }
        // Different drawing backends round translucent channels differently. Bound both endpoints,
        // so a token just above 4.5 under nearest rounding cannot fall below it under truncation.
        private static double inkRatio(int ink, int background, double base) {
            int alpha = ink >>> 24;
            if (alpha == 255) return ratio(luminance(ink), base);
            int low = 0xff000000, high = 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int weighted = ((ink >>> shift) & 255) * alpha + ((background >>> shift) & 255) * (255 - alpha);
                low |= (weighted / 255) << shift;
                high |= ((weighted + 254) / 255) << shift;
            }
            double lo = luminance(low), hi = luminance(high);
            return base <= lo ? ratio(lo, base) : base >= hi ? ratio(hi, base) : 1.0;
        }
        static int foreground(int ink, int backing) {
            int alpha = ink >>> 24;
            if (alpha == 0 || (backing >>> 24) != 255) return ink;
            double base = luminance(backing);
            if (inkRatio(ink, backing, base) >= 4.5) return ink;
            int opaque = ink | 0xff000000;
            boolean alphaOnly = alpha < 255 && ratio(luminance(opaque), base) >= 4.5;
            int pole = ratio(0, base) >= ratio(1, base) ? 0xff000000 : 0xffffffff;
            int low = alphaOnly ? alpha : 0, high = 255;
            while (high - low > 1) {
                int mid = (low + high) / 2;
                int candidate = alphaOnly ? (mid << 24) | (ink & 0xffffff) : blend(opaque, pole, mid);
                if (inkRatio(candidate, backing, base) >= 4.5) high = mid;
                else low = mid;
            }
            return alphaOnly ? (high << 24) | (ink & 0xffffff) : blend(opaque, pole, high);
        }
        static int readerCanvas(String html) {
            String prefix = "<head><style>/*mail-reader-surface:";
            int root = html.indexOf("<html data-email-reader");
            if (root < 0 || root > 1200) return 0;
            int at = html.indexOf("<head>", root);
            if (at < 0 || at - root > 640 || !html.startsWith(prefix, at)) return 0;
            at += prefix.length();
            if (at + 8 > html.length() || !html.startsWith("*/", at + 6)) return 0;
            int color = 0;
            for (int i = 0; i < 6; i++) {
                int digit = Character.digit(html.charAt(at + i), 16);
                if (digit < 0) return 0;
                color = (color << 4) | digit;
            }
            return color | 0xff000000;
        }
    }
}
