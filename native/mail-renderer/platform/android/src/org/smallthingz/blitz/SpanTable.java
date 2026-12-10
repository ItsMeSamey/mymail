package org.smallthingz.blitz;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;

/** Android mounting surface for the native spanning-table layout. */
final class SpanTable extends ViewGroup {
    static { ViewTree.Library.ensureLoaded(); }

    private final ViewTree.Spans spans;
    private final float density;
    private final boolean rtl;
    private final TableViewport.Listener listener;
    private float[] boxes;
    private boolean failed, notified;

    SpanTable(Context context, ViewTree.Spans spans, float density, boolean rtl, TableViewport.Listener listener) {
        super(context);
        this.spans = spans;
        this.density = density;
        this.rtl = rtl;
        this.listener = listener;
        setLayoutDirection(rtl ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        accessibilityNative(info);
    }

    private native void accessibilityNative(AccessibilityNodeInfo info);

    native void addCell(ViewGroup cell);

    private void attachCellAccessibility(View text, int row, int rowSpan, int column) {
        text.setAccessibilityDelegate(new AccessibilityDelegate() {
            @SuppressWarnings("deprecation")
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(
                        row, rowSpan, column, 1, false));
            }
        });
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        measureNative(widthSpec, heightSpec);
    }

    private native void measureNative(int widthSpec, int heightSpec);

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        layoutNative();
    }

    private native void layoutNative();

    private void postUnsupported() {
        post(new Runnable() { @Override public void run() { listener.unsupported(); } });
    }

    private void postReady() {
        post(new Runnable() { @Override public void run() { if (!failed) listener.ready(); } });
    }

    @Override protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }
}
