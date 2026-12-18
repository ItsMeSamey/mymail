package org.smallthingz.blitz;

/** App paint bridge. The renderer itself reads the same Rust source directly. */
public final class ReaderTextContrast {
    static { System.loadLibrary("smallthingz_ui_jni"); }
    private ReaderTextContrast() {}

    public static native int over(int color, int backing);
    public static native int foreground(int ink, int backing);
    static native int readerCanvas(String html);
    public static final int RGB = 0, ARGB = 1, BACKGROUND = 2, SUBSTITUTION = 3;
    public static native long paint(String input, int mode);
}
