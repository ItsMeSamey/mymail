
package app.smallthings.email.legacy.helper;

import android.database.Cursor;
import android.text.TextUtils;

public class Utility {

    private static native long subjectRange(String subject);
    private static native boolean remoteImages(String message);

    public static boolean arrayContains(Object[] a, Object o) {
        for (Object element : a) {
            if (element.equals(o)) {
                return true;
            }
        }
        return false;
    }

    public static boolean arrayContainsAny(Object[] a, Object... o) {
        for (Object element : a) {
            if (arrayContains(o, element)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Combines the given Objects into a single String using
     * each Object's toString() method and the separator character
     * between each part.
     *
     * @param parts
     * @param separator
     * @return new String
     */
    public static String combine(Iterable<?> parts, char separator) {
        if (parts == null) {
            return null;
        }
        return TextUtils.join(String.valueOf(separator), parts);
    }

    /**
     * Extract the 'original' subject value, by ignoring leading
     * response/forward marker and '[XX]' formatted tags (as many mailing-list
     * software do).
     *
     * <p>
     * Result is also trimmed.
     * </p>
     *
     * @param subject
     *            Never <code>null</code>.
     * @return Never <code>null</code>.
     */
    public static String stripSubject(final String subject) {
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        long range = subjectRange(subject);
        if (range < 0) throw new IllegalStateException("Invalid grouped subject range");
        return subject.substring((int) (range >>> 32), (int) range);
    }

    public static boolean hasExternalImages(final String message) {
        app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load();
        return remoteImages(message);
    }

    /**
     * Unconditionally close a Cursor.  Equivalent to {@link Cursor#close()},
     * if cursor is non-null.  This is typically used in finally blocks.
     *
     * @param cursor cursor to close
     */
    public static void closeQuietly(final Cursor cursor) {
        if (cursor != null) {
            cursor.close();
        }
    }
}
