package org.smallthingz.blitz;

import android.content.res.Configuration;
import java.util.function.Supplier;

/** One small, committed image-free layout offered by a pressed row to its authoritative reader. */
public final class PlainLayoutTransfer<T> {
    static final class Viewport {
        final Object window;
        final int width, height;
        final float density;
        final boolean dark, fit;
        final Configuration configuration;

        Viewport(Object window, int width, int height, float density, boolean dark, boolean fit,
                Configuration configuration) {
            this.window = window;
            this.width = width;
            this.height = height;
            this.density = density;
            this.dark = dark;
            this.fit = fit;
            this.configuration = new Configuration(configuration);
        }
    }

    private T layout;
    private String projected;
    private Viewport viewport;
    private boolean spent;

    void offer(String projected, Viewport viewport, T layout, boolean imageFree) {
        try {
            ViewTree.Library.ensureLoaded();
            offerNative(projected, viewport, layout, imageFree);
        } catch (LinkageError unavailable) {
            // A pressed preview is optional; keep the selected preparation path available.
        }
    }

    private synchronized native void offerNative(String projected, Viewport viewport, T layout, boolean imageFree);

    T takeOrPrepare(String projected, Viewport viewport, Supplier<T> prepare) {
        T result;
        try {
            ViewTree.Library.ensureLoaded();
            result = takeNative(projected, viewport);
        } catch (LinkageError unavailable) {
            result = null;
        }
        return result != null ? result : prepare.get();
    }

    private synchronized native T takeNative(String projected, Viewport viewport);
}
