package org.smallthingz.blitz;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

/** Mounts each source cell once and measures its selectable content with Android fonts. */
final class SpanTable extends ViewGroup {
    private final ViewTree.Spans spans;
    private final float gapX, gapY;
    private final boolean rtl;
    private final TableViewport.Listener listener;
    private final float[] sizes;
    private float[] boxes;
    private boolean failed, notified;

    SpanTable(Context context, ViewTree.Spans spans, float density, boolean rtl, TableViewport.Listener listener) {
        super(context);
        this.spans = spans;
        this.gapX = spans.gapX * density;
        this.gapY = spans.gapY * density;
        this.rtl = rtl;
        this.listener = listener;
        this.sizes = new float[spans.cells.length * 2];
        setLayoutDirection(rtl ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
    }

    @SuppressWarnings("deprecation")
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.TableLayout");
        info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(spans.rows, spans.columns, false));
    }

    void addCell(ViewGroup cell) {
        final int at = getChildCount() * 3;
        cell.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (cell.getChildCount() == 1 && cell.getChildAt(0) instanceof TextView) {
            cell.getChildAt(0).setAccessibilityDelegate(new AccessibilityDelegate() {
                @SuppressWarnings("deprecation")
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(
                            spans.places[at], spans.places[at + 2], spans.places[at + 1], 1, false));
                }
            });
        }
        addView(cell);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        if (!failed) {
            int width = MeasureSpec.getSize(widthSpec);
            boolean singleLine = true;
            for (int i = 0; i < getChildCount(); i++) {
                ViewGroup cell = (ViewGroup)getChildAt(i);
                cell.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
                singleLine &= cell.getChildCount() == 1 && cell.getChildAt(0) instanceof TextView &&
                        ((TextView)cell.getChildAt(0)).getLineCount() == 1;
                sizes[2 * i] = cell.getMeasuredWidth();
                sizes[2 * i + 1] = cell.getMeasuredHeight();
            }
            if (singleLine && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                boxes = EmailHtmlView.layoutIntrinsicTable(spans, sizes, gapX, gapY, width, rtl);
            } else boxes = null;
            if (boxes != null && boxes.length == 2 + getChildCount() * 4) {
                int w = Math.round(boxes[0]), h = Math.round(boxes[1]);
                if (w <= width && (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED ||
                        h <= MeasureSpec.getSize(heightSpec))) {
                    boolean fits = true;
                    for (int i = 0; i < getChildCount(); i++) {
                        int at = 2 + i * 4;
                        ViewGroup cell = (ViewGroup)getChildAt(i);
                        cell.measure(exact(extent(at)), exact(extent(at + 1)));
                        fits &= cell.getMeasuredWidth() >= sizes[2 * i] && cell.getMeasuredHeight() >= sizes[2 * i + 1] &&
                                ((TextView)cell.getChildAt(0)).getLineCount() == 1;
                    }
                    if (fits) {
                        setMeasuredDimension(w, h);
                        return;
                    }
                }
            }
            failed = true;
            boxes = null;
            setVisibility(INVISIBLE);
            post(new Runnable() { @Override public void run() { listener.unsupported(); } });
        }
        setMeasuredDimension(0, 0);
    }

    private int extent(int at) {
        return Math.round(boxes[at] + boxes[at + 2]) - Math.round(boxes[at]);
    }

    private static int exact(int size) { return MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY); }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (boxes == null) return;
        for (int i = 0; i < getChildCount(); i++) {
            int at = 2 + i * 4;
            int x = Math.round(boxes[at]), y = Math.round(boxes[at + 1]);
            View cell = getChildAt(i);
            cell.layout(x, y, x + cell.getMeasuredWidth(), y + cell.getMeasuredHeight());
        }
        if (!notified) {
            notified = true;
            post(new Runnable() { @Override public void run() { if (!failed) listener.ready(); } });
        }
    }

    @Override protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }
}
