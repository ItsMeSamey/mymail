package org.smallthingz.blitz;

import android.content.Context;
import android.graphics.Rect;
import android.util.SparseArray;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TableLayout;
import android.widget.TableRow;

/** Android host for native representative geometry and the outer scroller's live rows. */
final class TableViewport extends ViewGroup implements ViewTreeObserver.OnPreDrawListener {
    static { ViewTree.Library.ensureLoaded(); }

    interface Rows { TableRow create(int index); }
    interface Listener { void ready(); void unsupported(); }

    static final class Reference extends TableLayout {
        static { ViewTree.Library.ensureLoaded(); }

        final int[] classes, counts;

        Reference(Context context, TablePlan plan) {
            super(context);
            classes = plan.classes;
            counts = nativeCounts(classes, plan.representatives.size());
        }

        private static native int[] nativeCounts(int[] classes, int count);

        @Override protected void onMeasure(int width, int height) {
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            nativeMeasure(width, height);
        }

        private native void nativeMeasure(int width, int height);
    }

    private final Rows rows;
    private final Listener listener;
    private final Reference reference;
    private final Rect clip = new Rect();
    private final SparseArray<TableLayout> live = new SparseArray<>();
    private int[] tops, widths;
    private int rowLeft, rowWidth;
    private boolean failed, notified;

    TableViewport(Context context, Reference reference, Rows rows, Listener listener) {
        super(context);
        this.reference = reference;
        this.rows = rows;
        this.listener = listener;
        setLayoutDirection(reference.getLayoutDirection());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
    }

    @Override protected void onMeasure(int width, int height) {
        nativeMeasure(width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        nativeLayout(right - left, bottom - top);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int handled = nativeDispatchKeyEvent(event);
        return handled < 0 ? super.dispatchKeyEvent(event) : handled != 0;
    }

    @Override public View focusSearch(View focused, int direction) {
        nativeFocusSearch(focused, direction);
        return super.focusSearch(focused, direction);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        super.onDetachedFromWindow();
    }

    @Override public boolean onPreDraw() {
        nativePreDraw();
        return true;
    }

    private native void nativeMeasure(int width, int height);
    private native void nativeLayout(int width, int height);
    private native int nativeDispatchKeyEvent(KeyEvent event);
    private native void nativeFocusSearch(View focused, int direction);
    private native void nativePreDraw();

    private void postUnsupported() { post(listener::unsupported); }

    private void postReady() { post(() -> { if (!failed) listener.ready(); }); }
}
