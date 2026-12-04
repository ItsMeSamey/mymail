package org.smallthingz.blitz;

import android.content.Context;
import android.graphics.Rect;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.util.SparseArray;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ScrollView;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import java.util.Arrays;

/** Stock column allocation from representative rows, with real visible rows in the outer scroller. */
final class TableViewport extends ViewGroup implements ViewTreeObserver.OnPreDrawListener {
    interface Rows { TableRow create(int index); }
    interface Listener { void ready(); void unsupported(); }

    static final class Reference extends TableLayout {
        final int[] classes, counts;
        Reference(Context context, TablePlan plan) {
            super(context);
            classes = plan.classes;
            counts = new int[plan.representatives.size()];
            for (int id : classes) counts[id]++;
        }
        @Override protected void onMeasure(int width, int height) {
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int natural = getPaddingTop() + getPaddingBottom();
            for (int i = 0; i < counts.length; i++) {
                natural = Math.addExact(natural, Math.multiplyExact(counts[i],getChildAt(i).getMeasuredHeight()));
            }
            setMeasuredDimension(getMeasuredWidthAndState(), resolveSizeAndState(natural,height,
                    getMeasuredHeightAndState() & MEASURED_STATE_MASK));
        }
    }

    private static final class Geometry {
        final int[] tops, widths;
        final int rowLeft, rowWidth;
        Geometry(Reference table) {
            TableRow first = (TableRow)table.getChildAt(0);
            tops = new int[table.classes.length+1];
            widths = new int[first.getChildCount()];
            rowLeft = first.getLeft();
            rowWidth = first.getWidth();
            int[] heights = new int[table.getChildCount()];
            int y = first.getTop();
            for (int i=0; i<heights.length; i++) {
                TableRow row = (TableRow)table.getChildAt(i);
                if (row.getTop()!=y || row.getHeight()<=0 || row.getWidth()!=rowWidth || row.getLeft()!=rowLeft ||
                        row.getChildCount()!=widths.length) throw UnsupportedDocumentException.tableBudgetExceeded();
                for (int j=0; j<widths.length; j++) {
                    View cell=row.getChildAt(j);
                    TableRow.LayoutParams lp=(TableRow.LayoutParams)cell.getLayoutParams();
                    int width=cell.getWidth()+lp.leftMargin+lp.rightMargin;
                    if (i==0) widths[j]=width;
                    if (lp.span!=1 || lp.gravity>=0 || lp.column!=-1 || width<=0 || widths[j]!=width ||
                            cell.getVisibility()!=VISIBLE || !safeNumericLines(cell))
                        throw UnsupportedDocumentException.tableBudgetExceeded();
                }
                heights[i]=row.getHeight();
                y=row.getBottom();
            }
            tops[0]=first.getTop();
            for (int i=0; i<table.classes.length; i++) tops[i+1]=Math.addExact(tops[i],heights[table.classes[i]]);
        }
        // Different ASCII digits can share a class only when their hard line fits without wrapping.
        private static boolean safeNumericLines(View view) {
            if (view instanceof TextView) {
                TextView widget=(TextView)view;
                Layout l=widget.getLayout();
                if (l==null) return false;
                CharSequence text=widget.getText();
                for (int line=0;line<l.getLineCount();line++) {
                    if (l.getEllipsisCount(line)!=0) return false;
                    int start=l.getLineStart(line);
                    if (start==0 || text.charAt(start-1)=='\n') continue;
                    int p=start-1;
                    while (p>=0 && text.charAt(p)!='\n') p--;
                    for (p++; p<text.length() && text.charAt(p)!='\n'; p++) {
                        char ch=text.charAt(p);
                        if (ch>='0' && ch<='9') return false;
                    }
                }
            } else if (view instanceof ViewGroup) {
                ViewGroup g=(ViewGroup)view;
                for (int i=0;i<g.getChildCount();i++) if (!safeNumericLines(g.getChildAt(i))) return false;
            }
            return true;
        }
        boolean same(Geometry g) {
            return g!=null && rowLeft==g.rowLeft && rowWidth==g.rowWidth &&
                    Arrays.equals(tops,g.tops) && Arrays.equals(widths,g.widths);
        }
        int rowAt(int y) {
            int lo=0,hi=tops.length-1;
            while (lo<hi) {
                int mid=(lo+hi)>>>1;
                if (tops[mid+1]<=y) lo=mid+1;
                else hi=mid;
            }
            return lo;
        }
    }

    private static final int MAX_WINDOW_ROWS = 48;
    // At most one extra keyboard owner, one accessibility owner and one keyboard lookahead.
    private static final int MAX_LIVE_ROWS = MAX_WINDOW_ROWS + 3;
    private final Rows rows;
    private final Listener listener;
    private final Reference reference;
    private final Rect clip=new Rect();
    private final SparseArray<TableLayout> live=new SparseArray<>();
    private Geometry geometry;
    private boolean failed,notified;

    TableViewport(Context context, Reference reference, Rows rows, Listener listener) {
        super(context);
        this.reference=reference;
        this.rows=rows;
        this.listener=listener;
        setLayoutDirection(reference.getLayoutDirection());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
    }
    private void reject() {
        if (failed) return;
        failed=true;
        post(new Runnable() { @Override public void run() { listener.unsupported(); } });
    }
    @Override protected void onMeasure(int width,int height) {
        if (!failed) {
            try {
                reference.measure(width,height);
                setMeasuredDimension(reference.getMeasuredWidthAndState(),reference.getMeasuredHeightAndState());
                return;
            } catch (ArithmeticException unsupported) { reject(); }
        }
        setMeasuredDimension(resolveSize(0,width),resolveSize(1,height));
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom) {
        if (failed) return;
        try {
            reference.layout(0,0,right-left,bottom-top);
            Geometry measured=new Geometry(reference);
            if (!measured.same(geometry)) {
                geometry=measured;
                for (int i=0;i<live.size();i++) layoutRow(live.keyAt(i),live.valueAt(i));
            }
            reconcile();
        } catch (UnsupportedDocumentException | ArithmeticException unsupported) { reject(); }
    }
    private int count() { return geometry.tops.length-1; }
    private void reconcile() {
        if (failed || geometry==null) return;
        boolean shown=getLocalVisibleRect(clip);
        int from=shown ? Math.max(0,geometry.rowAt(clip.top)-1) : 0;
        int to=shown ? Math.min(count(),geometry.rowAt(clip.bottom)+2) : 0;
        // A very tall viewport or subpixel rows would defeat bounded mounting.
        if (to-from>MAX_WINDOW_ROWS) { reject(); return; }
        for (int i=live.size()-1;i>=0;i--) {
            int index=live.keyAt(i);
            TableLayout slot=live.valueAt(i);
            if ((index<from || index>=to) && !slot.hasFocus() && !hasAccessibilityFocus(slot)) {
                removeViewInLayout(slot);
                live.removeAt(i);
            }
        }
        for (int i=from;i<to && !failed;i++) ensureRow(i);
    }
    private static boolean hasAccessibilityFocus(View v) {
        if (v.isAccessibilityFocused()) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g=(ViewGroup)v;
            for (int i=0;i<g.getChildCount();i++) if (hasAccessibilityFocus(g.getChildAt(i))) return true;
        }
        return false;
    }
    private void ensureRow(int index) {
        if (live.get(index)!=null) return;
        TableRow row=rows.create(index);
        TableLayout slot=new TableLayout(getContext());
        slot.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        slot.addView(row,new TableLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT));
        live.put(index,slot);
        addViewInLayout(slot,live.indexOfKey(index),new LayoutParams(geometry.rowWidth,
                geometry.tops[index+1]-geometry.tops[index]),true);
        layoutRow(index,slot);
    }
    @SuppressWarnings("deprecation")
    private void layoutRow(int index,TableLayout slot) {
        TableRow row=(TableRow)slot.getChildAt(0);
        for (int i=0;i<geometry.widths.length;i++) {
            View cell=row.getChildAt(i);
            TableRow.LayoutParams lp=(TableRow.LayoutParams)cell.getLayoutParams();
            int width=geometry.widths[i]-lp.leftMargin-lp.rightMargin;
            if (lp.width!=width) { lp.width=width; cell.forceLayout(); row.forceLayout(); slot.forceLayout(); }
        }
        int top=geometry.tops[index],height=geometry.tops[index+1]-top;
        slot.measure(MeasureSpec.makeMeasureSpec(geometry.rowWidth,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
        // The native table derives row height with an unconstrained height as well.
        if (slot.getMeasuredHeight()!=height || row.getMeasuredHeight()!=height) {
            reject();
            return;
        }
        slot.layout(geometry.rowLeft,top,geometry.rowLeft+geometry.rowWidth,top+height);
        invalidate(slot.getLeft(),top,slot.getRight(),top+height);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (!failed && event.getAction() == KeyEvent.ACTION_DOWN && event.hasNoModifiers() &&
                (key == KeyEvent.KEYCODE_MOVE_HOME || key == KeyEvent.KEYCODE_PAGE_UP) &&
                isStandaloneFocusedLink(findFocus())) {
            // A focused link can handle Home as local line navigation before the enclosing scroller.
            for (ViewParent parent = getParent(); parent != null; parent = parent.getParent()) {
                if (parent instanceof ScrollView) {
                    ScrollView scroll = (ScrollView) parent;
                    if (scroll.getScrollY() > 0) {
                        if (key == KeyEvent.KEYCODE_PAGE_UP) return scroll.pageScroll(FOCUS_UP);
                        scroll.scrollTo(scroll.getScrollX(), 0);
                        return true;
                    }
                    break;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private static boolean isStandaloneFocusedLink(View focused) {
        if (!(focused instanceof TextView)) return false;
        TextView label = (TextView) focused;
        if (label.onCheckIsTextEditor() || label.getKeyListener() != null ||
                label.getSelectionStart() != label.getSelectionEnd() || !(label.getText() instanceof Spanned)) return false;
        Spanned text = (Spanned) label.getText();
        if (text.length() == 0) return false;
        ClickableSpan[] links = text.getSpans(0, text.length(), ClickableSpan.class);
        return links.length == 1 && text.getSpanStart(links[0]) == 0 && text.getSpanEnd(links[0]) == text.length();
    }

    @Override public View focusSearch(View focused,int direction) {
        int step=direction==FOCUS_FORWARD || direction==FOCUS_DOWN ? 1
                : direction==FOCUS_BACKWARD || direction==FOCUS_UP ? -1 : 0;
        if (!failed && geometry!=null && step!=0) {
            View current=focused;
            while (current!=null && current.getParent()!=this) {
                ViewParent p=current.getParent();
                current=p instanceof View ? (View)p : null;
            }
            if (current instanceof TableLayout) {
                int pos=live.indexOfValue((TableLayout)current);
                if (pos>=0) {
                    int next=live.keyAt(pos)+step;
                    if (next>=0 && next<count() && live.get(next)==null) {
                        // Repeated key searches can advance before another draw retires old rows.
                        if (live.size()>=MAX_LIVE_ROWS) reconcile();
                        if (!failed && live.get(next)==null) {
                            if (live.size()>=MAX_LIVE_ROWS) reject();
                            else ensureRow(next);
                        }
                    }
                }
            }
        }
        return super.focusSearch(focused,direction);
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
        reconcile();
        if (!failed && geometry!=null && !notified) {
            notified=true;
            post(new Runnable() { @Override public void run() { if (!failed) listener.ready(); } });
        }
        return true;
    }
}
