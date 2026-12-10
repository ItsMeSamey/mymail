package org.smallthingz.blitz;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.style.ImageSpan;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.smallthingz.blitz.ViewTree.Element;
import org.smallthingz.blitz.ViewTree.Style;

/** Displays an HTML message using Android views and system fonts. */
public class EmailHtmlView extends FrameLayout {
    public interface LinkListener {
        void onLinkClicked(String url);
    }

    public interface ContentTargetListener {
        boolean onTarget(ContentTarget target);
    }

    /** The native text or image under a message-body long press. */
    public static final class ContentTarget {
        public final String link;
        public final String linkText;
        public final String imageSource;

        ContentTarget(String link, String linkText, String imageSource) {
            this.link = link;
            this.linkText = linkText;
            this.imageSource = imageSource;
        }
    }

    /** Resolved HTML for a particular CSS viewport. Safe to prepare on a worker thread. */
    public static final class Document {
        final Element body;
        final ViewTree.Spans spans;
        private final Object identity = new Object();
        final float fixedWidthCss;
        final int widthPx;
        private final int interactiveTableParts;

        // Each resolved row and cell mounts a separate Android View on the main thread.
        boolean exceedsInteractiveTableBudget() { return interactiveTableParts > 600; }

        TablePlan windowedTablePlan() { return TablePlan.find(body, interactiveTableParts); }

        void requireInteractiveTableBudget() {
            if (exceedsInteractiveTableBudget()) {
                throw UnsupportedDocumentException.tableBudgetExceeded();
            }
        }

        final String[] images;

        final String paragraphFlow;

        private Document(ViewTree tree, int widthPx) {
            this(tree, widthPx, "");
        }

        Document(ViewTree tree, int widthPx, String paragraphFlow) {
            this.paragraphFlow = paragraphFlow;
            this.body = tree.body;
            this.spans = tree.spans;
            this.interactiveTableParts = tree.interactiveTableParts;
            this.fixedWidthCss = tree.fixedWidths[0];
            this.images = tree.images;
            this.widthPx = widthPx;
        }
    }

    private LinkListener linkListener;
    private ContentTarget contentTarget;
    private ContentTargetListener contentTargetListener;
    private int textZoom = 100;
    private boolean autoFitWidth = true;
    final MailRenderWork work = new MailRenderWork();
    private AndroidLayout activeLayout;

    private long measurePass;
    private boolean measuringBody;

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        measurePass++;
        measuringBody = true;
        try {
            super.onMeasure(widthSpec, heightSpec);
        } finally {
            measuringBody = false;
        }
    }

    final boolean fitsWidth() { return autoFitWidth; }

    public void setAutoFitWidth(boolean enabled) {
        autoFitWidth = enabled;
    }

    public EmailHtmlView(Context context) {
        this(context, null);
    }

    public EmailHtmlView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setTextZoom(int percent) {
        textZoom = Math.max(1, percent);
    }

    public void setLinkListener(LinkListener listener) {
        linkListener = listener;
    }

    public void setContentTargetListener(ContentTargetListener listener) {
        contentTargetListener = listener;
    }

    public ContentTarget getContentTarget() {
        return contentTarget;
    }

    /**
     * Resolve the message's CSS using a viewport in physical pixels. Use the width of
     * the containing view so width media queries match the content.
     */
    public static Document prepare(Context context, String html, int widthPx, int heightPx) {
        int mode = context.getResources().getConfiguration().uiMode;
        boolean dark = (mode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return prepare(context, html, widthPx, heightPx, dark);
    }

    public static Document prepare(Context context, String html, int widthPx, int heightPx, boolean dark) {
        return prepare(context, html, widthPx, heightPx, dark, false);
    }

    static Document prepare(Context context, String html, int widthPx, int heightPx, boolean dark, boolean allowSpans) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        ResolvedTree resolved = renderTree(html, widthPx, heightPx, metrics.density, dark);
        if (!allowSpans && resolved.tree.length != 0 && resolved.tree[0] == 3) {
            throw UnsupportedDocumentException.tableRowSpan();
        }
        return decodeTree(resolved.tree, ReaderTextContrast.readerCanvas(html), widthPx, resolved.paragraphFlow);
    }

    // Constructed by the direct renderer and by the compatibility path from the same parsed body.
    private static final class ResolvedTree {
        final byte[] tree;
        final String paragraphFlow;

        private ResolvedTree(byte[] tree, String paragraphFlow) {
            this.tree = tree;
            this.paragraphFlow = paragraphFlow;
        }
    }

    private static ResolvedTree renderTree(String html, int widthPx, int heightPx, float density, boolean dark) {
        Objects.requireNonNull(html, "html");
        if (html.length() > MailDom.MAX_INPUT) throw new UnsupportedDocumentException("HTML exceeds 1 MiB");
        byte[] utf8 = html.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MailDom.MAX_INPUT) throw new UnsupportedDocumentException("HTML exceeds 1 MiB");
        float width = widthPx / density, height = heightPx / density;
        try {
            ViewTree.Library.ensureLoaded();
            try {
                ResolvedTree resolved = nativeRenderHtml(utf8, width, height, density, dark);
                if (resolved != null) return resolved;
            } catch (UnsatisfiedLinkError olderRenderer) {
                // An older producer only supports the inert DOM wire.
            }
            MailDom.Parsed parsed = MailDom.read(html);
            return new ResolvedTree(nativeRender(parsed.wire, width, height, density, dark), parsed.paragraphFlow);
        } catch (UnsupportedDocumentException unsupported) {
            throw unsupported;
        } catch (IllegalArgumentException | UnsatisfiedLinkError | NoClassDefFoundError rejected) {
            UnsupportedDocumentException fallback = new UnsupportedDocumentException("Native document layout unavailable");
            fallback.initCause(rejected);
            throw fallback;
        }
    }

    private static Document decodeTree(byte[] tree, int canvas, int widthPx, String flow) {
        try {
            return new Document(ViewTree.read(tree, canvas), widthPx, flow);
        } catch (IOException exception) {
            throw new IllegalStateException("Invalid renderer output", exception);
        }
    }

    /** Opaque output for one exact projected source and native viewport. Contains no Android objects. */
    public static final class LayoutWire {
        public static final int MAX_RETAINED_BYTES = 96 * 1024;
        // Stylo resolves this document on its calling thread. Font-relative CSS queries
        // use platform typefaces which may update independently of the app or OS image.
        private static final ThreadLocal<Boolean> measuredFont = new ThreadLocal<>();
        private final boolean portable;
        private final byte[] tree;
        private final String paragraphFlow;
        private final int canvas, width, height;
        private final float density;
        private final boolean dark;

        private LayoutWire(byte[] tree, String flow, int canvas, int width, int height, float density,
                boolean dark, boolean portable) {
            this.portable = portable;
            this.tree = tree;
            this.paragraphFlow = flow;
            this.canvas = canvas;
            this.width = width;
            this.height = height;
            this.density = density;
            this.dark = dark;
        }

        /** Resolve an exact projected document on a worker, using the ordinary native layout path. */
        public static LayoutWire prepare(String html, int width, int height, float density, boolean dark) {
            try {
                ViewTree.Library.ensureLoaded();
                return prepareNative(html, width, height, density, dark);
            } catch (LinkageError unavailable) {
                UnsupportedDocumentException fallback =
                        new UnsupportedDocumentException("Native document layout unavailable");
                fallback.initCause(unavailable);
                throw fallback;
            }
        }

        private static native LayoutWire prepareNative(String html, int width, int height, float density, boolean dark);

        /** Return a bounded compressed record, or null when this wire cannot be persisted. */
        public native byte[] exportRecord(byte[] binding, float fontScale);

        /** Read only after the caller has independently established the current source and appearance. */
        public static LayoutWire importRecord(byte[] record, byte[] binding, int width, int height,
                float density, float fontScale, boolean dark) {
            try {
                ViewTree.Library.ensureLoaded();
                return importRecordNative(record, binding, width, height, density, fontScale, dark);
            } catch (LinkageError unavailable) {
                return null;
            }
        }

        private static native LayoutWire importRecordNative(byte[] record, byte[] binding, int width,
                int height, float density, float fontScale, boolean dark);

        public native long retainedBytes();

        native boolean matches(int w, int h, float scale, boolean useDark);

        native Document decode();

        private static int deflate(byte[] raw, byte[] record) {
            Deflater compressor = new Deflater(Deflater.BEST_SPEED);
            try {
                compressor.setInput(raw);
                compressor.finish();
                int count = compressor.deflate(record, 4, record.length - 4);
                return compressor.finished() ? count : -1;
            } finally {
                compressor.end();
            }
        }

        private static boolean inflate(byte[] record, byte[] raw) {
            Inflater decompressor = new Inflater();
            try {
                decompressor.setInput(record, 4, record.length - 4);
                return decompressor.inflate(raw) == raw.length && decompressor.finished()
                        && decompressor.getRemaining() == 0;
            } catch (DataFormatException corrupt) {
                return false;
            } finally {
                decompressor.end();
            }
        }
    }

    /** Text is available immediately. Supplied picture bytes are decoded off the main thread. */
    public void setDocument(Document doc, Map<String, byte[]> images) {
        Objects.requireNonNull(doc, "document");
        work.cancel();
        displayDocument(doc, null);
        if (activeLayout == null) return;
        if (images == null || images.isEmpty()) {
            finishPictures(doc);
            return;
        }
        AndroidLayout target = activeLayout;
        byte[][] sources = new byte[doc.images.length][];
        for (int i = 1; i < sources.length; i++) sources[i] = images.get(doc.images[i]);
        float density = getResources().getDisplayMetrics().density;
        boolean fit = autoFitWidth;
        work.submit(new Runnable() {
            @Override public void run() {
                MailImageBatch batch = new MailImageBatch(doc, density, fit);
                for (int i = 1; i < sources.length && !Thread.currentThread().isInterrupted(); i++) {
                    batch.decode(i, sources[i]);
                }
                MailRenderWork.onMain(new Runnable() {
                    @Override public void run() {
                        if (target != activeLayout) return;
                        target.showPictures(batch.pictures);
                        finishPictures(doc);
                    }
                });
            }
        });
    }

    final void clearDocument() {
        work.cancel();
        activeLayout = null;
        contentTarget = null;
        removeAllViews();
    }

    final void updatePictures(Document doc, MailImageBatch.Picture[] pictures) {
        if (activeLayout != null && activeLayout.documentId == doc.identity) activeLayout.showPictures(pictures);
    }

    // Remaining slots show authored alternatives once all eligible image sources are exhausted.
    final void finishPictures(Document doc) {
        if (activeLayout != null && activeLayout.documentId == doc.identity) activeLayout = null;
    }

    final TableWitnessClasses snapshotTableMetrics(Document doc) {
        AndroidLayout layout = new AndroidLayout(doc);
        return new TableWitnessClasses(new MessageTextView().getPaint(), layout.density, layout.fontScale);
    }

    final void displayDocument(Document doc, MailImageBatch.Picture[] images) {
        displayDocument(doc, images, null, null);
    }

    final void displayDocument(Document doc, MailImageBatch.Picture[] images,
            TablePlan plan, TableViewport.Listener listener) {
        if (doc.spans != null && listener == null) throw UnsupportedDocumentException.tableRowSpan();
        contentTarget = null;
        activeLayout = null;
        if (doc.body == null) {
            removeAllViews();
            return;
        }
        AndroidLayout layout = new AndroidLayout(doc);
        activeLayout = layout;
        layout.windowedTable = plan;
        layout.windowListener = listener;
        FrameLayout.LayoutParams params = layout.rootParams(doc.body.style);
        View content = layout.block(doc.body, null, doc.paragraphFlow);
        if (images != null) layout.showPictures(images);
        if (layout.pendingSlots.isEmpty()) activeLayout = null;
        removeAllViews();
        if (!autoFitWidth && layout.widthPx > doc.widthPx) {
            android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(getContext());
            params.width = Math.max(1, layout.widthPx - params.leftMargin - params.rightMargin);
            content.setMinimumWidth(params.width);
            scroll.addView(content, params);
            addView(scroll, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else {
            addView(content, params);
        }
    }

    /** Synchronous convenience for short messages. */
    public void setHtml(String html, Map<String, byte[]> images) {
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = getWidth() > 0 ? getWidth() : metrics.widthPixels;
        setDocument(prepare(getContext(), html, width, metrics.heightPixels), images);
    }

    // A persisted V3 record can be the first document opened in this process.
    static float[] layoutIntrinsicTable(ViewTree.Spans spans, float[] sizes, float gapX, float gapY,
            float available, boolean rtl) {
        try {
            ViewTree.Library.ensureLoaded();
            return nativeIntrinsicTable(spans.rows, spans.columns, spans.places, sizes, gapX, gapY, available, rtl);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            return null;
        }
    }

    private static native float[] nativeIntrinsicTable(int rows, int columns, byte[] places, float[] sizes,
            float gapX, float gapY, float available, boolean rtl);

    private static native ResolvedTree nativeRenderHtml(byte[] html, float width, float height,
            float density, boolean dark);

    private static native byte[] nativeRender(byte[] dom, float width, float height,
            float density, boolean dark);

    // Compatibility callback for older renderer libraries. Current Stylo measures through Rust JNI.
    private static float[] measureFont(String family, int weight, boolean italic, float size) {
        if (Boolean.FALSE.equals(LayoutWire.measuredFont.get())) LayoutWire.measuredFont.set(true);
        Paint paint = new Paint();
        paint.setTypeface(typeface(family, weight, italic));
        paint.setTextSize(Math.max(0, Math.min(1024, size)));
        Rect bounds = new Rect();
        paint.getTextBounds("x", 0, 1, bounds);
        float xHeight = -bounds.top;
        paint.getTextBounds("H", 0, 1, bounds);
        return new float[] {xHeight, paint.measureText("0"), -bounds.top,
                paint.measureText("水"), -paint.ascent()};
    }

    private static Typeface typeface(String family, int weight, boolean italic) {
        Typeface normal = Typeface.create(family, Typeface.NORMAL);
        return Typeface.create(normal, Math.max(1, Math.min(1000, weight)), italic);
    }

    private final class MessageTextView extends TextView {
        private float pressX;
        private float pressY;

        MessageTextView() {
            super(EmailHtmlView.this.getContext());
            setOnLongClickListener(new OnLongClickListener() {
                @Override public boolean onLongClick(View view) {
                    return openContextTarget();
                }
            });
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                pressX = event.getX();
                pressY = event.getY();
                // A selectable link with its own click listener owns its whole box.
                // View otherwise consumes the first UP solely to acquire touch focus.
                if (hasOnClickListeners() && isFocusableInTouchMode() && !isFocused()) {
                    requestFocus();
                }
            }
            return super.onTouchEvent(event);
        }

        private boolean openContextTarget() {
            if (getLayout() == null || !(getText() instanceof Spanned)) {
                return false;
            }
            Spanned text = (Spanned) getText();
            int offset = getOffsetForPosition(pressX, pressY);
            if (offset < 0) {
                return false;
            }
            MessageLinkSpan[] links = text.getSpans(offset, offset, MessageLinkSpan.class);
            MessageImageSpan[] images = text.getSpans(offset, offset, MessageImageSpan.class);
            MessageLinkSpan link = links.length == 0 ? null : links[0];
            String image = images.length == 0 ? null : images[0].source;
            if (link == null && image == null) {
                return false;
            }
            String label = link == null ? null : text.subSequence(text.getSpanStart(link), text.getSpanEnd(link)).toString();
            contentTarget = new ContentTarget(link == null ? null : link.url, label, image);
            return contentTargetListener == null
                    ? EmailHtmlView.this.showContextMenu() : contentTargetListener.onTarget(contentTarget);
        }
    }

    private final class MessageLinkSpan extends ClickableSpan {
        final String url;

        MessageLinkSpan(String url) {
            this.url = url;
        }

        @Override public void onClick(View widget) {
            if (linkListener != null) {
                linkListener.onLinkClicked(url);
            }
        }

        @Override public void updateDrawState(TextPaint paint) {}
    }

    private static final class MessageImageSpan extends ImageSpan {
        final String source;

        MessageImageSpan(BitmapDrawable image, String source) {
            super(image);
            this.source = source;
        }
    }

    private static final class FullWidthTable extends TableLayout {
        boolean measuringExactWidth;
        boolean singleColumnRows;
        float[] artworkWidths;
        TextView[] inlineArtwork;
        int inlineSpacing;
        boolean inlineMetricsDirty;
        float[] inlineMinWidths;

        FullWidthTable(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            try {
                beforeMeasure(widthSpec);
                super.onMeasure(widthSpec, heightSpec);
            } finally {
                measuringExactWidth = false;
            }
        }

        private native void beforeMeasure(int widthSpec);
    }

    /** Only a real TableRow's own final measure traverses its cells using resolved column widths.
     * TableLayout probes its single-span cells directly beforehand to obtain intrinsic widths. */
    private static final class NestedTableRow extends TableRow {
        boolean measuringRow;
        boolean hasDeferredChild;

        NestedTableRow(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            try {
                beforeMeasure();
                super.onMeasure(widthSpec, heightSpec);
            } finally {
                measuringRow = false;
            }
        }

        private native void beforeMeasure();
    }

    private static final class PositionedBlockParams extends LinearLayout.LayoutParams {
        final int authoredGravity;

        PositionedBlockParams(int width, int height, byte align) {
            super(width, height);
            authoredGravity = align == ViewTree.CENTER ? Gravity.CENTER_HORIZONTAL
                    : align == ViewTree.RIGHT ? Gravity.RIGHT : Gravity.LEFT;
            gravity = authoredGravity;
        }
    }

    private static class PositionedBlockColumn extends LinearLayout {
        private final boolean hasPositionedBlocks;
        private final int startGravity;

        PositionedBlockColumn(Context context, Element node) {
            super(context);
            hasPositionedBlocks = node.hasPositionedBlocks;
            startGravity = (node.style.format & 8) != 0 ? Gravity.RIGHT : Gravity.LEFT;
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            beforeLayout(left, right);
            super.onLayout(changed, left, top, right, bottom);
        }

        private native void beforeLayout(int left, int right);
    }

    /** A nested table's intrinsic measurements can be requested many times by its ancestors.
     * Reuse only identical probes in this synchronous body traversal. Each row still lays out
     * the same live children from a full measurement with its final parent constraints. */
    private final class NestedTableCell extends PositionedBlockColumn {
        private static final int CAPACITY = 4;
        private final int[] measurements = new int[CAPACITY * 3];
        private long pass;
        private int count;
        private int next;
        boolean deferred;

        NestedTableCell(Context context, Element node) { super(context, node); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int probe = beforeMeasure(EmailHtmlView.this, widthSpec, heightSpec);
            if (probe == 2) return;
            super.onMeasure(widthSpec, heightSpec);
            if (probe == 1) afterMeasure(widthSpec);
        }

        private native int beforeMeasure(EmailHtmlView owner, int widthSpec, int heightSpec);

        private native void afterMeasure(int widthSpec);

        private void setProbeSize(int widthAndState, int heightAndState) {
            setMeasuredDimension(widthAndState, heightAndState);
        }
    }

    private final class AndroidLayout {
        private final EmailHtmlView owner = EmailHtmlView.this;
        TablePlan windowedTable;
        TableViewport.Listener windowListener;
        private final float density;
        private final float fontScale = getResources().getConfiguration().fontScale * textZoom / 100f;
        private final int widthPx;
        private final Object documentId;
        private final String[] sources;
        private final ViewTree.Spans spans;
        private final List<ImageSlot> pendingSlots = new ArrayList<>();

        AndroidLayout(Document doc) {
            this.documentId = doc.identity;
            this.sources = doc.images;
            this.spans = doc.spans;
            long metrics = layoutWidth(doc.widthPx, doc.fixedWidthCss,
                    getResources().getDisplayMetrics().density, autoFitWidth);
            this.widthPx = (int) (metrics >>> 32);
            this.density = Float.intBitsToFloat((int) metrics);
        }

        private static native long layoutWidth(int widthPx, float fixedWidthCss, float screenDensity, boolean fitWidth);

        native View block(Element node, String href, String paragraphFlow);

        private native FrameLayout.LayoutParams rootParams(Style style);

        private SpanTable newSpanTable(Style style) {
            return new SpanTable(getContext(), spans, density, (style.format & 8) != 0, windowListener);
        }

        private TableLayout newTable(TablePlan plan, boolean fullWidth) {
            if (plan != null) return new TableViewport.Reference(getContext(), plan);
            return fullWidth ? new FullWidthTable(getContext()) : new TableLayout(getContext());
        }

        private TableViewport newViewport(TableViewport.Reference reference, TablePlan plan) {
            return new TableViewport(getContext(), reference,
                    index -> (TableRow) block(plan.rows.get(index), null, ""), windowListener);
        }

        private TableRow newRow(boolean nested) {
            return nested ? new NestedTableRow(getContext()) : new TableRow(getContext());
        }

        private LinearLayout newColumn(Element node, int mode) {
            if (mode == 1) return new NestedTableCell(getContext(), node);
            if (mode == 2) return new PositionedBlockColumn(getContext(), node);
            return new LinearLayout(getContext());
        }

        private LinearLayout.LayoutParams newPositionedParams(int width, int height, int placement) {
            return new PositionedBlockParams(width, height, (byte) placement);
        }

        private TextView newMessageTextView() { return new MessageTextView(); }

        private MessageLinkSpan newMessageLinkSpan(String href) { return new MessageLinkSpan(href); }

        private void bindStandaloneClick(TextView label, MessageLinkSpan action) {
            label.setOnClickListener(action::onClick);
        }

        private void addImageSlot(Element node, int start, int end, TextView view) {
            ImageSlot slot = new ImageSlot(node, start, end);
            slot.view = view;
            pendingSlots.add(slot);
        }

        private final class ImageSlot {
            final Element node;
            final int start, end;
            TextView view;
            ImageSlot(Element node, int start, int end) { this.node = node; this.start = start; this.end = end; }
        }

        void showPictures(MailImageBatch.Picture[] pictures) {
            nativeShowPictures(owner, this, pictures);
        }
    }

    private static native void nativeShowPictures(EmailHtmlView owner, AndroidLayout layout,
            MailImageBatch.Picture[] pictures);
}
