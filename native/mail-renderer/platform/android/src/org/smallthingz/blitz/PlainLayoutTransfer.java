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

        boolean matches(Viewport other) {
            return window != null && window == other.window && width == other.width && height == other.height &&
                    density == other.density && dark == other.dark && fit == other.fit &&
                    configuration.equals(other.configuration);
        }
    }

    private T layout;
    private String projected;
    private Viewport viewport;
    private boolean spent;

    synchronized void offer(String projected, Viewport viewport, T layout, boolean imageFree) {
        if (spent) return;
        this.projected = imageFree ? projected : null;
        this.viewport = imageFree ? viewport : null;
        this.layout = imageFree ? layout : null;
    }

    T takeOrPrepare(String projected, Viewport viewport, Supplier<T> prepare) {
        T result = take(projected, viewport);
        return result != null ? result : prepare.get();
    }

    private synchronized T take(String projected, Viewport viewport) {
        T result = layout != null && this.projected == projected && this.viewport.matches(viewport) ? layout : null;
        spent = true;
        this.projected = null;
        this.viewport = null;
        this.layout = null;
        return result;
    }
}
