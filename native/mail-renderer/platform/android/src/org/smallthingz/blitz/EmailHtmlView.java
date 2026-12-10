package org.smallthingz.blitz;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.Spannable;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.ViewGroup.MarginLayoutParams;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.smallthingz.blitz.ViewTree.Element;
import org.smallthingz.blitz.ViewTree.Style;

/** Displays an HTML message using Android views and system fonts. */
public class EmailHtmlView extends FrameLayout {
    private static final class Library {
        static { System.loadLibrary("blitz_android_host"); }
        static void ensureLoaded() {}
    }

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
            Library.ensureLoaded();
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

        /** Resolve an exact projected document on a worker, using the ordinary native layout path. */
        public static LayoutWire prepare(String html, int width, int height, float density, boolean dark) {
            return new LayoutWire(html, width, height, density, dark);
        }

        LayoutWire(String html, int width, int height, float density, boolean dark) {
            measuredFont.set(false);
            try {
                ResolvedTree resolved = renderTree(html, width, height, density, dark);
                tree = resolved.tree;
                paragraphFlow = resolved.paragraphFlow;
                portable = !measuredFont.get();
            } finally {
                measuredFont.remove();
            }
            canvas = ReaderTextContrast.readerCanvas(html);
            this.width = width;
            this.height = height;
            this.density = density;
            this.dark = dark;
        }

        // The caller's digest binds exact projected source, account/message/root, display policy
        // and installed producer revision. Data is only for the app's bounded private cache.
        private static final int STORAGE_VERSION = 0x4c570001;
        private static final int KEY_LENGTH = 32;
        private static final int FIXED_BYTES = 4 + KEY_LENGTH + 4 * 5 + 1 + 4 + 4;
        private static final int MAX_RECORD = MAX_RETAINED_BYTES + 128;

        private LayoutWire(byte[] tree, String flow, int canvas, int width, int height, float density, boolean dark) {
            this.portable = true;
            this.tree = tree;
            this.paragraphFlow = flow;
            this.canvas = canvas;
            this.width = width;
            this.height = height;
            this.density = density;
            this.dark = dark;
        }

        /** Return a bounded compressed record, or null when this wire cannot be persisted. */
        public byte[] exportRecord(byte[] binding, float fontScale) {
            if (!portable || binding == null || binding.length != KEY_LENGTH || retainedBytes() > MAX_RETAINED_BYTES ||
                    !validScale(fontScale) || !validScale(density) || width <= 0 || height <= 0) return null;
            int length = FIXED_BYTES + paragraphFlow.length() * 2 + tree.length;
            ByteBuffer raw = ByteBuffer.allocate(length);
            raw.putInt(STORAGE_VERSION).put(binding).putInt(width).putInt(height).putFloat(density)
                    .putFloat(fontScale).putInt(canvas).put((byte) (dark ? 1 : 0)).putInt(paragraphFlow.length());
            for (int i = 0; i < paragraphFlow.length(); i++) raw.putChar(paragraphFlow.charAt(i));
            raw.putInt(tree.length).put(tree);
            if (raw.hasRemaining()) throw new AssertionError();
            Deflater compressor = new Deflater(Deflater.BEST_SPEED);
            try {
                compressor.setInput(raw.array());
                compressor.finish();
                byte[] packed = new byte[Math.min(MAX_RECORD, length + 128)];
                ByteBuffer.wrap(packed).putInt(length);
                int count = compressor.deflate(packed, 4, packed.length - 4);
                return compressor.finished() ? Arrays.copyOf(packed, 4 + count) : null;
            } finally {
                compressor.end();
            }
        }

        private static boolean validScale(float scale) {
            return scale > 0 && !Float.isInfinite(scale);
        }

        /** Read only after the caller has independently established the current source and appearance. */
        public static LayoutWire importRecord(byte[] record, byte[] binding, int width, int height,
                float density, float fontScale, boolean dark) {
            if (record == null || record.length < 5 || record.length > MAX_RECORD ||
                    binding == null || binding.length != KEY_LENGTH || width <= 0 || height <= 0 ||
                    !validScale(density) || !validScale(fontScale)) return null;
            int length = ByteBuffer.wrap(record).getInt();
            if (length < FIXED_BYTES || length > MAX_RETAINED_BYTES) return null;
            byte[] bytes = new byte[length];
            Inflater decompressor = new Inflater();
            try {
                decompressor.setInput(record, 4, record.length - 4);
                int decoded = decompressor.inflate(bytes);
                if (decoded != length || !decompressor.finished() || decompressor.getRemaining() != 0) return null;
            } catch (DataFormatException corrupt) {
                return null;
            } finally {
                decompressor.end();
            }
            ByteBuffer raw = ByteBuffer.wrap(bytes);
            if (raw.getInt() != STORAGE_VERSION) return null;
            for (byte value : binding) if (raw.get() != value) return null;
            if (raw.getInt() != width || raw.getInt() != height || raw.getFloat() != density ||
                    raw.getFloat() != fontScale) return null;
            int canvas = raw.getInt();
            if (raw.get() != (dark ? 1 : 0)) return null;
            int chars = raw.getInt();
            if (chars < 0 || chars > (raw.remaining() - 4) / 2) return null;
            StringBuilder flow = new StringBuilder(chars);
            for (int i = 0; i < chars; i++) flow.append(raw.getChar());
            int size = raw.getInt();
            if (size <= 0 || size != raw.remaining() || 128L + 2L * chars + size > MAX_RETAINED_BYTES) return null;
            byte[] tree = new byte[size];
            raw.get(tree);
            try {
                ViewTree.read(tree, canvas);
            } catch (IOException malformed) {
                return null;
            }
            return new LayoutWire(tree, flow.toString(), canvas, width, height, density, dark);
        }

        public long retainedBytes() {
            return 128L + tree.length + 2L * paragraphFlow.length();
        }

        boolean matches(int w, int h, float scale, boolean useDark) {
            return width == w && height == h && density == scale && dark == useDark;
        }

        Document decode() {
            return decodeTree(tree, canvas, width, paragraphFlow);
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
        Style style = doc.body.style;
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                layout.dimension(style.width, LayoutParams.MATCH_PARENT),
                layout.dimension(style.height, LayoutParams.WRAP_CONTENT));
        layout.margins(params, style);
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
            Library.ensureLoaded();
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
            measuringExactWidth = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY && MeasureSpec.getSize(widthSpec) > 0;
            if (artworkWidths != null) {
                int available = measuringExactWidth ? MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight() : 0;
                setArtworkWidths(available);
            }
            try {
                super.onMeasure(widthSpec, heightSpec);
            } finally {
                measuringExactWidth = false;
            }
        }

        // The CSS auto-table algorithm distributes positive excess width in proportion to
        // these columns' intrinsic widths. Android normally leaves it all at the trailing edge.
        private void setArtworkWidths(int available) {
            TableRow row = (TableRow) getChildAt(0);
            // Preserve fractional intrinsic widths until the final track edges are rounded.
            // Recompute intrinsic text and replacement widths after the existing ImageSpan
            // publication requests layout. All leaves come from the same resolved document.
            double total = 0;
            double minimum = 0;
            for (int i = 0; i < artworkWidths.length; i++) {
                if (inlineMetricsDirty) {
                    TextView leaf = inlineArtwork[i];
                    artworkWidths[i] = Layout.getDesiredWidth(leaf.getText(), leaf.getPaint());
                    inlineMinWidths[i] = minInlineWidth(leaf, artworkWidths[i]);
                }
                total += artworkWidths[i];
                minimum += inlineArtwork == null ? Math.round(artworkWidths[i]) : inlineMinWidths[i];
            }
            inlineMetricsDirty = false;
            int tracksWidth = available - inlineSpacing * (artworkWidths.length + 1);
            boolean fits = total > 0 && tracksWidth >= minimum;
            boolean shrink = fits && inlineArtwork != null && tracksWidth < total;
            double proportion = shrink ? (tracksWidth - minimum) / (total - minimum) : 0;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            double consumed = 0;
            int last = 0;
            for (int i = 0; i < artworkWidths.length; i++) {
                consumed += shrink ? inlineMinWidths[i] + proportion * (artworkWidths[i] - inlineMinWidths[i])
                        : artworkWidths[i];
                int edge = !fits ? 0 : (int) Math.round(shrink ? consumed : consumed * tracksWidth / total);
                View cell = row.getChildAt(i);
                TableRow.LayoutParams params = (TableRow.LayoutParams) cell.getLayoutParams();
                int requested = fits ? edge - last : LayoutParams.WRAP_CONTENT;
                if (inlineArtwork != null) {
                    int start = fits ? inlineSpacing : 0;
                    int end = i == artworkWidths.length - 1 ? start : 0;
                    int left = rtl ? end : start;
                    int right = rtl ? start : end;
                    if (params.leftMargin != left || params.rightMargin != right) {
                        params.leftMargin = left;
                        params.rightMargin = right;
                        cell.forceLayout();
                        row.forceLayout();
                    }
                }
                if (params.width != requested) {
                    params.width = requested;
                    cell.forceLayout();
                    row.forceLayout();
                }
                last = edge;
            }
        }

        private static float minInlineWidth(TextView leaf, float maxWidth) {
            CharSequence text = leaf.getText();
            Spanned spans = (Spanned) text;
            if (spans.getSpans(0, text.length(), MessageImageSpan.class).length > 0) return maxWidth;
            android.icu.text.BreakIterator lines = android.icu.text.BreakIterator.getLineInstance(leaf.getTextLocale());
            lines.setText(text.toString());
            float minimum = 0;
            for (int start = lines.first(), end = lines.next(); end != android.icu.text.BreakIterator.DONE;
                    start = end, end = lines.next()) {
                int inkEnd = end;
                while (inkEnd > start && text.charAt(inkEnd - 1) == ' ') inkEnd--;
                minimum = Math.max(minimum, Layout.getDesiredWidth(text, start, inkEnd, leaf.getPaint()));
            }
            return minimum;
        }
    }

    /** Only a real TableRow's own final measure traverses its cells using resolved column widths.
     * TableLayout probes its single-span cells directly beforehand to obtain intrinsic widths. */
    private static final class NestedTableRow extends TableRow {
        boolean measuringRow;
        boolean hasDeferredChild;

        NestedTableRow(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (hasDeferredChild) {
                hasDeferredChild = false;
                for (int i = 0; i < getChildCount(); i++) {
                    View cell = getChildAt(i);
                    if (cell instanceof NestedTableCell && ((NestedTableCell) cell).deferred) {
                        ((NestedTableCell) cell).deferred = false;
                        cell.forceLayout();
                    }
                }
            }
            measuringRow = true;
            try {
                super.onMeasure(widthSpec, heightSpec);
            } finally {
                measuringRow = false;
            }
        }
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
            if (hasPositionedBlocks) {
                int available = right - left - getPaddingLeft() - getPaddingRight();
                for (int i = 0; i < getChildCount(); i++) {
                    android.view.ViewGroup.LayoutParams raw = getChildAt(i).getLayoutParams();
                    if (!(raw instanceof PositionedBlockParams)) continue;
                    PositionedBlockParams params = (PositionedBlockParams) raw;
                    // CSS resolves automatic inline margins to zero when the margin box
                    // overflows. The containing block's direction chooses its physical start.
                    params.gravity = params.width + params.leftMargin + params.rightMargin > available
                            ? startGravity : params.authoredGravity;
                }
            }
            super.onLayout(changed, left, top, right, bottom);
        }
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
            NestedTableRow row = getParent() instanceof NestedTableRow ? (NestedTableRow) getParent() : null;
            if (!measuringBody || row == null || row.measuringRow || widthSpec != heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                return;
            }
            // In a single stretchable and shrinkable column, the final column width is
            // always the table's available width. Its intrinsic probe discards its height
            // and cannot affect that width. Let the real row measure the subtree once.
            if (row.getChildCount() == 1 && row.getParent() instanceof FullWidthTable) {
                FullWidthTable table = (FullWidthTable) row.getParent();
                TableRow.LayoutParams cell = (TableRow.LayoutParams) getLayoutParams();
                if (table.measuringExactWidth && (table.getChildCount() == 1 || table.singleColumnRows)
                        && cell.span == 1 && cell.column <= 0 && !table.isColumnCollapsed(0)
                        && table.isShrinkAllColumns() && table.isColumnStretchable(0)) {
                    setMeasuredDimension(resolveSize(0, widthSpec), resolveSize(0, heightSpec));
                    deferred = true;
                    row.hasDeferredChild = true;
                    row.forceLayout();
                    return;
                }
            }
            if (pass != measurePass) {
                pass = measurePass;
                count = 0;
                next = 0;
            }
            for (int i = 0; i < count; i++) {
                int index = 3 * i;
                if (measurements[index] == widthSpec) {
                    setMeasuredDimension(measurements[index + 1], measurements[index + 2]);
                    deferred = true;
                    row.hasDeferredChild = true;
                    row.forceLayout();
                    return;
                }
            }
            super.onMeasure(widthSpec, heightSpec);
            int index = 3 * next;
            measurements[index] = widthSpec;
            measurements[index + 1] = getMeasuredWidthAndState();
            measurements[index + 2] = getMeasuredHeightAndState();
            next = (next + 1) % CAPACITY;
            count = Math.min(CAPACITY, count + 1);
        }
    }

    /** TableLayout otherwise leaves unused row width to the right of the last cell. Only
     * explicitly full-width tables distribute that space, keeping fixed and artwork columns intrinsic. */
    private static final class TableColumns {
        private final BitSet flexible = new BitSet();
        private final BitSet reserved = new BitSet();
        private boolean supported = true;
        private int rows;
        Object[] onlyRow;
        private boolean oneArtworkColumn = true;
        boolean singleColumnRows = true;

        void includeRow(Object[] children) {
            Element sole = onlyElement(children);
            singleColumnRows &= sole != null && sole.kind == ViewTree.TABLE_CELL
                    && sole.colspan == 1 && !(sole.style.width >= 0);
            onlyRow = ++rows == 1 ? children : null;
            if (oneArtworkColumn) oneArtworkColumn = artwork(onlyElement(children)) != null;
            if (!supported) return;
            int column = 0;
            for (Object child : children) {
                if (!(child instanceof Element)) continue;
                Element cell = (Element) child;
                int end = column + cell.colspan;
                if (end > 128) {
                    supported = false;
                    return;
                }
                if (cell.style.width >= 0) {
                    reserved.set(column, end);
                } else {
                    int content = contentKind(cell);
                    if (content == FLOW) flexible.set(column, end);
                    if (content == ARTWORK && cell.colspan == 1) reserved.set(column);
                }
                column = end;
            }
        }

        private static final int EMPTY = 0, ARTWORK = 1, FLOW = 2;

        private static int contentKind(Element node) {
            if (node.tag == ViewTree.IMAGE) return ARTWORK;
            if (node.kind == ViewTree.TABLE) return FLOW;
            int kind = EMPTY;
            for (Object child : node.children) {
                if (child instanceof String && !((String) child).trim().isEmpty()) return FLOW;
                if (child instanceof Element) kind = Math.max(kind, contentKind((Element) child));
                if (kind == FLOW) return FLOW;
            }
            return kind;
        }

        void stretchTextColumns(TableLayout table) {
            if (!supported) return;
            if (oneArtworkColumn && rows > 0) table.setColumnStretchable(0, true);
            flexible.andNot(reserved);
            for (int column = flexible.nextSetBit(0); column >= 0; column = flexible.nextSetBit(column + 1)) {
                table.setColumnStretchable(column, true);
            }
        }
    }

    private static Element onlyElement(Object[] children) {
        Element found = null;
        for (Object child : children) {
            if (child instanceof String && ((String) child).trim().isEmpty()) continue;
            if (!(child instanceof Element) || found != null) return null;
            found = (Element) child;
        }
        return found;
    }

    private static Element artwork(Element cell) {
        if (cell == null || cell.kind != ViewTree.TABLE_CELL || cell.colspan != 1) return null;
        Style s = cell.style;
        if (!Float.isNaN(s.width) || s.border != 0 || s.padLeft != 0 || s.padRight != 0
                || s.marginLeft != 0 || s.marginRight != 0) return null;
        Element image = onlyElement(cell.children);
        if (image == null || !image.autoArtworkColumn) return null;
        Style i = image.style;
        return i.border == 0 && i.padLeft == 0 && i.padRight == 0
                && i.marginLeft == 0 && i.marginRight == 0 ? image : null;
    }

    private static boolean containsTable(Element node) {
        for (Object child : node.children) {
            if (child instanceof Element) {
                Element element = (Element) child;
                if (element.kind == ViewTree.TABLE || (!element.inline() && containsTable(element))) return true;
            }
        }
        return false;
    }

    private static boolean nestedCell(Element node) {
        return node.kind == ViewTree.TABLE_CELL && node.colspan == 1 && containsTable(node);
    }

    private static boolean hasNestedCell(Element row) {
        for (Object child : row.children) {
            if (child instanceof Element && nestedCell((Element) child)) return true;
        }
        return false;
    }

    private final class AndroidLayout {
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
            float screenDensity = getResources().getDisplayMetrics().density;
            int intrinsic = Math.max(doc.widthPx, Math.min(65535, Math.round(doc.fixedWidthCss * screenDensity)));
            this.widthPx = autoFitWidth ? doc.widthPx : intrinsic;
            this.density = autoFitWidth && intrinsic > doc.widthPx && doc.widthPx > 0
                    ? screenDensity * doc.widthPx / intrinsic : screenDensity;

        }

        View block(Element node, String href, String paragraphFlow) {
            Style style = node.style;
            int kind = node.kind;
            int tag = node.tag;
            LinearLayout box;
            if (kind == ViewTree.SPAN_TABLE) {
                SpanTable table = new SpanTable(getContext(), spans, density, (style.format & 8) != 0, windowListener);
                for (Element cell : spans.cells) {
                    LinearLayout content = (LinearLayout)block(cell, null, "");
                    content.setLayoutDirection((cell.style.format & 8) != 0 ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
                    content.setGravity(Gravity.CENTER_VERTICAL);
                    table.addCell(content);
                }
                decorate(table, style);
                return table;
            }
            if (kind == ViewTree.TABLE) {
                final TablePlan plan = windowedTable;
                boolean windowed = plan != null && plan.table == node;
                TableColumns columns = style.width == LayoutParams.MATCH_PARENT ? new TableColumns() : null;
                TableLayout table;
                if (windowed) table = new TableViewport.Reference(getContext(), plan);
                else table = columns == null ? new TableLayout(getContext()) : new FullWidthTable(getContext());
                table.setShrinkAllColumns(true);
                if (columns != null) {
                    // HTML direction selects the first physical column independently of the app locale.
                    table.setLayoutDirection((style.format & 8) != 0 ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
                }
                addTableChildren(table, windowed ? plan.representatives.toArray() : node.children, columns);
                if (columns != null) {
                    columns.stretchTextColumns(table);
                    if (windowedTable == null) {
                        // Immutable rows are classified once, not scanned by each cell probe.
                        ((FullWidthTable) table).singleColumnRows = columns.singleColumnRows
                                && columns.rows > 0 && table.getChildCount() == columns.rows;
                    }
                    if (!windowed && columns.onlyRow != null && table.getChildCount() == 1) {
                        FullWidthTable full = (FullWidthTable) table;
                        full.artworkWidths = artworkWidths(columns.onlyRow);
                        if (full.artworkWidths == null) inlineArtwork(full, columns.onlyRow);
                    }
                }
                if (windowed) {
                    decorate(table, style);
                    TableViewport viewport = new TableViewport(getContext(), (TableViewport.Reference)table,
                            new TableViewport.Rows() {
                                @Override public TableRow create(int index) {
                                    return (TableRow)block(plan.rows.get(index), null, "");
                                }
                            }, windowListener);
                    decorate(viewport, style);
                    return viewport;
                }
                box = table;
            } else if (kind == ViewTree.TABLE_ROW) {
                TableRow row = hasNestedCell(node) ? new NestedTableRow(getContext()) : new TableRow(getContext());
                addTableCells(row, node.children);
                box = row;
            } else {
                if (nestedCell(node)) box = new NestedTableCell(getContext(), node);
                else if (node.hasPositionedBlocks) box = new PositionedBlockColumn(getContext(), node);
                else box = new LinearLayout(getContext());
                boolean horizontal = kind == ViewTree.ROW || kind == ViewTree.ROW_REVERSE;
                box.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
                box.setBaselineAligned(false);
                if (tag == ViewTree.RULE) {
                    View rule = new View(getContext());
                    rule.setBackgroundColor(style.color);
                    box.addView(rule, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                            Math.max(1, px(1))));
                } else if (tag == ViewTree.IMAGE || tag == ViewTree.BREAK) {
                    InlineText text = new InlineText();
                    appendInline(node, text, new Run(node), href);
                    flush(box, text, style, node, horizontal);
                } else {
                    fill(box, node, style, horizontal, href, paragraphFlow);
                }
            }
            decorate(box, style);
            return box;
        }

        // A single auto-width row whose cells contain only definite artwork has known
        // min/max contributions. Keep mixed, spanning, explicitly sized and intrinsic tables on
        // their normal table measurement. All original views, spans and image slots remain live.
        private float[] artworkWidths(Object[] children) {
            int count = 0;
            for (Object child : children) {
                if (child instanceof Element) count++;
                else if (!(child instanceof String) || !((String) child).trim().isEmpty()) return null;
            }
            if (count < 2 || count > 128) return null;
            float[] widths = new float[count];
            int index = 0;
            for (Object child : children) {
                if (!(child instanceof Element)) continue;
                Element image = artwork((Element) child);
                if (image == null) return null;
                float width = image.style.width * density;
                if (Math.round(width) < 1) return null;
                widths[index++] = width;
            }
            return widths;
        }

        // One automatic row made entirely of inline images with selectable alternatives.
        // Use the live intrinsic width. Its authored width alone describes a decoded picture.
        private void inlineArtwork(FullWidthTable table, Object[] children) {
            TableRow row = (TableRow) table.getChildAt(0);
            int count = row.getChildCount();
            if (count < 2 || count > 16) return;
            int index = 0;
            int spacing = -1;
            TextView[] leaves = null;
            for (Object child : children) {
                if (child instanceof String && ((String) child).trim().isEmpty()) continue;
                if (!(child instanceof Element) || index >= count) return;
                Element cell = (Element) child;
                Element image = onlyElement(cell.children);
                if (cell.kind != ViewTree.TABLE_CELL || cell.colspan != 1 || image == null
                        || image.inlineTrackSpacing < 0 || image.alt.length() > 256 || image.style.space() != 0 || (spacing >= 0 && spacing != image.inlineTrackSpacing)) return;
                LinearLayout host = (LinearLayout) row.getChildAt(index);
                if (host.getChildCount() != 1 || !(host.getChildAt(0) instanceof TextView)) return;
                if (leaves == null) leaves = new TextView[count];
                leaves[index++] = (TextView) host.getChildAt(0);
                spacing = image.inlineTrackSpacing;
            }
            if (index == count) {
                table.inlineArtwork = leaves;
                table.inlineSpacing = px(spacing);
                table.inlineMetricsDirty = true;
                table.inlineMinWidths = new float[count];
                table.artworkWidths = new float[count];
            }
        }

        private void fill(LinearLayout box, Element node, Style style, boolean horizontal,
                String href, String paragraphFlow) {
            if (node.tag == ViewTree.LINK && !node.href.isEmpty()) {
                href = node.href;
            }
            if (!horizontal && href == null && node.children.length == 1 && node.children[0] instanceof Element
                    && addStandaloneLink(box, node, (Element) node.children[0])) return;
            Run parent = new Run(node);
            InlineText text = new InlineText();
            if (node.tag == ViewTree.LIST_ITEM) {
                text.styled("• ", parent, href);
            }
            Object[] children = node.children;
            boolean plainFlow = node.kind == ViewTree.BLOCK && node.tag == ViewTree.GENERIC && href == null;
            boolean solidBackground = plainFlow && Color.alpha(style.background) == 255;
            if (solidBackground) {
                for (Object child : children) {
                    if (child instanceof Element) {
                        Style childStyle = ((Element) child).style;
                        if (childStyle.marginTop < 0 || childStyle.marginBottom < 0) {
                            solidBackground = false;
                            break;
                        }
                    }
                }
            }
            boolean collapseParagraphs = plainFlow && !paragraphFlow.isEmpty();
            boolean firstParagraph = true;
            double previousBottom = 0;
            boolean reverse = node.kind == ViewTree.ROW_REVERSE || node.kind == ViewTree.COLUMN_REVERSE;
            for (int offset = 0; offset < children.length; offset++) {
                int index = reverse ? children.length - offset - 1 : offset;
                Object child = children[index];
                if (child instanceof Element && !((Element) child).inline()) {
                    flush(box, text, style, node, horizontal);
                    Element element = (Element) child;
                    LinearLayout.LayoutParams childParams = params(element, horizontal);
                    if (element.kind == ViewTree.SPAN_TABLE) {
                        childParams.gravity = (style.format & 8) != 0 ? Gravity.RIGHT : Gravity.LEFT;
                    }
                    if (collapseParagraphs) {
                        if (firstParagraph) {
                            if (paragraphFlow.equals("quirks")) childParams.topMargin = 0;
                            firstParagraph = false;
                        } else {
                            double top = element.style.marginTop;
                            double collapsed = Math.max(0, Math.max(previousBottom, top))
                                    + Math.min(0, Math.min(previousBottom, top));
                            childParams.topMargin = px(collapsed) - px(previousBottom);
                        }
                        previousBottom = element.style.marginBottom;
                    }
                    if (!plainFlow || !addPlainParagraph(box, element, childParams,
                            solidBackground ? style.background : Color.TRANSPARENT)) {
                        box.addView(block(element, href, ""), childParams);
                    }
                } else {
                    appendInline(child, text, parent, href);
                }
            }
            flush(box, text, style, node, horizontal);
        }

        /** Keep the text widget at the same bounds when its plain, auto-sized block has no separate paint. */
        private boolean addPlainParagraph(LinearLayout parent, Element node, LinearLayout.LayoutParams params, int parentPaint) {
            Style style = node.style;
            if (node.kind != ViewTree.BLOCK || node.tag != ViewTree.GENERIC ||
                    node.children.length == 0 || !Float.isNaN(style.width) || !Float.isNaN(style.height) || style.border != 0 ||
                    (style.background != Color.TRANSPARENT && style.background != parentPaint)) return false;

            for (Object child : node.children) {
                if (child instanceof Element && !ordinaryInlineText((Element) child)) return false;
            }
            InlineText text = new InlineText();
            Run run = new Run(node);
            for (Object child : node.children) appendInline(child, text, run, null);
            if (text.value.length() == 0) return false;

            // Move each already-rounded padding contribution to the text's external margin.
            // Its selection, touch and accessibility bounds remain inside the former padding.
            params.leftMargin += px(style.padLeft);
            params.topMargin += px(style.padTop);
            params.rightMargin += px(style.padRight);
            params.bottomMargin += px(style.padBottom);
            parent.addView(textView(text, style, node, run), params);
            return true;
        }

        private boolean ordinaryInlineText(Element node) {
            if (!node.inline() || (node.tag != ViewTree.GENERIC && node.tag != ViewTree.LINK &&
                    node.tag != ViewTree.BREAK) || !Float.isNaN(node.inlineLinkRadius)) return false;
            for (Object child : node.children) {
                if (child instanceof Element && !ordinaryInlineText((Element) child)) return false;
            }
            return true;
        }

        private boolean linkTextOnly(Element node) {
            for (Object child : node.children) {
                if (child instanceof Element) {
                    Element el = (Element) child;
                    if (!el.inline() || el.tag != ViewTree.GENERIC || !linkTextOnly(el)) return false;
                }
            }
            return true;
        }

        private boolean addStandaloneLink(LinearLayout box, Element parent, Element link) {
            Style s = link.style;
            if (Float.isNaN(link.inlineLinkRadius) || !Float.isNaN(s.width) || !Float.isNaN(s.height)
                    || (Color.alpha(s.background) == 0 && s.border == 0 && s.padLeft == 0
                    && s.padRight == 0 && s.padTop == 0 && s.padBottom == 0) || !linkTextOnly(link)) return false;
            Run run = new Run(link, null, true);
            InlineText text = new InlineText();
            // The link itself supplies the single action and background. Child ink and decorations
            // remain authored runs. Retain ordinary selection, accessibility spans and context actions.
            for (Object child : link.children) appendInline(child, text, run, null);
            if (!text.hasVisibleText || text.value.length() == 0) return false;
            MessageLinkSpan action = new MessageLinkSpan(link.href);
            text.value.setSpan(action, 0, text.value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            TextView label = textView(text, s, link, run);
            label.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { action.onClick(view); }
            });
            label.setFocusable(true);
            int border = px(s.border);
            GradientDrawable surface = new GradientDrawable();
            surface.setColor(s.background);
            surface.setCornerRadius(link.inlineLinkRadius * density);
            if (border > 0) surface.setStroke(border, s.borderColor);
            label.setBackground(surface);
            label.setPadding(px(s.padLeft) + border, px(s.padTop) + border,
                    px(s.padRight) + border, px(s.padBottom) + border);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT);
            margins(params, s);
            int align = parent.style.align();
            boolean rtl = (parent.style.format & 8) != 0;
            if (align == ViewTree.CENTER) params.gravity = Gravity.CENTER_HORIZONTAL;
            else if (align == ViewTree.RIGHT || (align == ViewTree.END && !rtl)
                    || (align != ViewTree.LEFT && align != ViewTree.END && rtl)) params.gravity = Gravity.RIGHT;
            else params.gravity = Gravity.LEFT;
            box.addView(label, params);
            return true;
        }

        private void addTableChildren(TableLayout table, Object[] children, TableColumns columns) {
            for (Object item : children) {
                if (!(item instanceof Element)) {
                    continue;
                }
                Element child = (Element) item;
                if (child.kind == ViewTree.TABLE_GROUP) {
                    addTableChildren(table, child.children, columns);
                } else {
                    if (columns != null && child.kind == ViewTree.TABLE_ROW) columns.includeRow(child.children);
                    table.addView(block(child, null, ""), new TableLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                }
            }
        }

        private void addTableCells(TableRow row, Object[] children) {
            for (Object item : children) {
                if (!(item instanceof Element)) {
                    continue;
                }
                Element cell = (Element) item;
                Style style = cell.style;
                TableRow.LayoutParams params = new TableRow.LayoutParams(
                        dimension(style.width, LayoutParams.WRAP_CONTENT),
                        dimension(style.height, LayoutParams.WRAP_CONTENT));
                params.span = cell.colspan;
                margins(params, style);
                LinearLayout child = (LinearLayout) block(cell, null, "");
                Element image = onlyElement(cell.children);
                if (image != null && image.cellImageVertical != 0 && Float.isNaN(style.height)) {
                    // Let the actual cell (including its background) span the row; position its
                    // existing image within it using the selected cell's computed vertical-align.
                    params.height = LayoutParams.MATCH_PARENT;
                    child.setGravity(Gravity.START | (image.cellImageVertical == 1 ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM));
                }
                row.addView(child, params);
            }
        }

        private LinearLayout.LayoutParams params(Element element, boolean horizontal) {
            Style style = element.style;
            int width = dimension(style.width, horizontal || element.kind == ViewTree.SPAN_TABLE
                    ? LayoutParams.WRAP_CONTENT : LayoutParams.MATCH_PARENT);
            int height = dimension(style.height, LayoutParams.WRAP_CONTENT);
            LinearLayout.LayoutParams params = !horizontal && element.horizontalBoxAlign() != 0
                    ? new PositionedBlockParams(width, height, element.horizontalBoxAlign()) : new LinearLayout.LayoutParams(width, height);
            margins(params, style);
            return params;
        }

        private void margins(MarginLayoutParams params, Style style) {
            params.setMargins(px(style.marginLeft), px(style.marginTop),
                    px(style.marginRight), px(style.marginBottom));
        }

        private void decorate(View view, Style style) {
            int border = px(style.border);
            view.setPadding(px(style.padLeft) + border, px(style.padTop) + border,
                    px(style.padRight) + border, px(style.padBottom) + border);
            int background = style.background;
            if (border > 0) {
                GradientDrawable borderDrawable = new GradientDrawable();
                borderDrawable.setColor(background);
                borderDrawable.setStroke(border, style.borderColor);
                view.setBackground(borderDrawable);
            } else if (background != Color.TRANSPARENT) {
                view.setBackgroundColor(background);
            }
        }

        private int dimension(float value, int fallback) {
            if (value == -1) {
                return LayoutParams.MATCH_PARENT;
            }
            return Float.isNaN(value) ? fallback : Math.max(0, px(value));
        }

        private int px(double css) {
            return (int) Math.round(Math.min(65535, Math.max(-65535, css * density)));
        }

        private int fontPx(double css) {
            return Math.min(1024, Math.max(1, px(css * fontScale)));
        }

        private void appendInline(Object item, InlineText text, Run inherited, String href) {
            if (item instanceof String) {
                text.append((String) item, inherited, href);
                return;
            }
            if (!(item instanceof Element)) {
                return;
            }
            Element node = (Element) item;
            Run run = node.style == inherited.style && node.textColor == inherited.color ? inherited : new Run(node, inherited);
            int tag = node.tag;
            if (tag == ViewTree.LINK && !node.href.isEmpty()) {
                href = node.href;
            }
            if (tag == ViewTree.BREAK) {
                text.lineBreak();
            } else if (tag == ViewTree.IMAGE) {
                if (node.image != 0 && node.style.width != 0 && node.style.height != 0) {
                    text.image(node, run, href);
                } else {
                    text.append(node.alt, run, href);
                }
            } else {
                for (Object child : node.children) {
                    appendInline(child, text, run, href);
                }
            }
        }

        private void flush(LinearLayout box, InlineText text, Style style, Element node,
                boolean horizontal) {
            if (text.value.length() == 0) {
                text.clear();
                return;
            }
            box.addView(textView(text, style, node, new Run(node)), new LinearLayout.LayoutParams(
                    horizontal ? LayoutParams.WRAP_CONTENT : LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT));
            text.clear();
        }

        private TextView textView(InlineText text, Style style, Element node, Run base) {
            TextView view = new MessageTextView();
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, base.size);
            view.setTypeface(base.font);
            view.setTextColor(base.color);
            view.setIncludeFontPadding(false);
            if (!Float.isNaN(style.lineHeight)) {
                view.setLineHeight(fontPx(style.lineHeight));
            }
            view.setTextDirection((style.format & 8) != 0 ? TEXT_DIRECTION_RTL : TEXT_DIRECTION_FIRST_STRONG);
            String lang = node.lang;
            if (!lang.isEmpty()) {
                view.setTextLocale(Locale.forLanguageTag(lang));
            }
            switch (style.align()) {
                case ViewTree.CENTER: view.setGravity(Gravity.CENTER_HORIZONTAL); break;
                case ViewTree.LEFT: view.setGravity(Gravity.LEFT); break;
                case ViewTree.RIGHT: view.setGravity(Gravity.RIGHT); break;
                case ViewTree.END: view.setGravity(Gravity.END); break;
                case ViewTree.JUSTIFY: view.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD); break;
                default: view.setGravity(Gravity.START);
            }
            view.setTextIsSelectable(true);
            if (text.hasLinks) {
                // The standard link movement method supports both click and free text selection.
                view.setMovementMethod(LinkMovementMethod.getInstance());
            }
            view.setText(text.value, TextView.BufferType.SPANNABLE);
            if (!text.slots.isEmpty()) {
                if (!text.hasVisibleText) view.setVisibility(GONE);
                for (ImageSlot slot : text.slots) slot.view = view;
                pendingSlots.addAll(text.slots);
            }
            return view;
        }

        private final class ImageSlot {
            final Element node;
            final int start, end;
            TextView view;
            ImageSlot(Element node, int start, int end) { this.node = node; this.start = start; this.end = end; }
        }

        void showPictures(MailImageBatch.Picture[] pictures) {
            int waiting = 0;
            for (int i = 0; i < pendingSlots.size(); i++) {
                ImageSlot slot = pendingSlots.get(i);
                MailImageBatch.Picture picture = pictures[slot.node.image];
                if (picture == null) {
                    pendingSlots.set(waiting++, slot);
                    continue;
                }
                BitmapDrawable image = drawable(slot.node, picture);
                if (image != null) {
                    Spannable text = (Spannable) slot.view.getText();
                    text.setSpan(new MessageImageSpan(image, sources[slot.node.image]), slot.start, slot.end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (slot.node.inlineTrackSpacing >= 0) {
                        android.view.ViewParent ancestor = slot.view.getParent();
                        while (ancestor instanceof View && !(ancestor instanceof TableLayout)) ancestor = ancestor.getParent();
                        if (ancestor instanceof FullWidthTable) {
                            FullWidthTable table = (FullWidthTable) ancestor;
                            if (table.inlineArtwork != null) table.inlineMetricsDirty = true;
                        }
                    }
                    slot.view.setVisibility(VISIBLE);
                    slot.view.requestLayout();
                    slot.view.invalidate();
                }
            }
            pendingSlots.subList(waiting, pendingSlots.size()).clear();
            if (waiting == 0 && activeLayout == this) activeLayout = null;
        }

        private BitmapDrawable drawable(Element node, MailImageBatch.Picture picture) {
            Style style = node.style;
            int declaredWidth = dimension(style.width, picture.naturalWidth);
            int declaredHeight = dimension(style.height, LayoutParams.WRAP_CONTENT);
            if (declaredWidth == 0 || declaredHeight == 0) {
                return null;
            }
            if (declaredWidth == LayoutParams.MATCH_PARENT) {
                declaredWidth = widthPx;
            }
            int width = Math.max(1, Math.min(widthPx, declaredWidth));
            int height = declaredHeight > 0 ? declaredHeight
                    : Math.max(1, Math.round((float) picture.naturalHeight * width / picture.naturalWidth));
            BitmapDrawable drawable = new BitmapDrawable(getResources(), picture.bitmap);
            drawable.setBounds(0, 0, width, Math.min(65535, height));
            return drawable;
        }

        private final class Run {
            final Style style;
            final Typeface font;
            final int size;
            final int color;
            final int background;
            final boolean underline;
            final boolean strike;
            final int space;

            Run(Element node) {
                this(node, null);
            }

            Run(Element node, Run parent) { this(node, parent, false); }

            Run(Element node, Run parent, boolean ownSurface) {
                Style style = node.style;
                this.style = style;
                font = typeface(style.font, (int) style.weight,
                        (style.format & 1) != 0);
                size = fontPx(style.size);
                color = node.textColor;
                int fill = style.background;
                background = ownSurface ? Color.TRANSPARENT : (fill != Color.TRANSPARENT || parent == null ? fill : parent.background);
                underline = (style.format & 2) != 0 || (parent != null && parent.underline);
                strike = (style.format & 4) != 0 || (parent != null && parent.strike);
                space = style.space();
            }
        }

        private final class InlineText {
            SpannableStringBuilder value = new SpannableStringBuilder();
            boolean pendingSpace;
            boolean hasLinks;
            boolean hasVisibleText;
            final List<ImageSlot> slots = new ArrayList<>();

            void clear() {
                value = new SpannableStringBuilder();
                pendingSpace = false;
                hasLinks = false;
                hasVisibleText = false;
                slots.clear();
            }

            void lineBreak() {
                pendingSpace = false;
                value.append('\n');
                hasVisibleText = true;
            }

            void append(String raw, Run run, String href) {
                StringBuilder normalized = new StringBuilder(raw.length());
                for (int i = 0; i < raw.length(); i++) {
                    char ch = raw.charAt(i);
                    boolean previousText = normalized.length() > 0
                            ? normalized.charAt(normalized.length() - 1) != '\n'
                            : value.length() > 0 && value.charAt(value.length() - 1) != '\n';
                    if (run.space == ViewTree.PRESERVE || run.space == ViewTree.SPACES) {
                        if (pendingSpace && previousText) {
                            normalized.append(' ');
                        }
                        pendingSpace = false;
                        normalized.append(ch == '\n' && run.space == ViewTree.SPACES ? ' ' : ch);
                    } else if (ch == '\n' && run.space == ViewTree.BREAKS) {
                        pendingSpace = false;
                        normalized.append('\n');
                    } else if (ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t' || ch == '\f') {
                        pendingSpace = previousText;
                    } else {
                        if (pendingSpace) {
                            normalized.append(' ');
                        }
                        pendingSpace = false;
                        normalized.append(ch);
                    }
                }
                styled(normalized, run, href);
            }

            void image(Element node, Run run, String href) {
                if (pendingSpace) {
                    styled(" ", run, href);
                    pendingSpace = false;
                }
                int start = value.length();
                boolean alreadyVisible = hasVisibleText;
                append(node.alt, run, href);
                if (value.length() == start) {
                    styled("\u200b", run, href);
                    hasVisibleText = alreadyVisible;
                }
                slots.add(new ImageSlot(node, start, value.length()));
            }

            void styled(CharSequence content, Run run, String href) {
                if (content.length() == 0) {
                    return;
                }
                int start = value.length();
                value.append(content);
                hasVisibleText = true;
                span(new TypefaceSpan(run.font), start);
                span(new AbsoluteSizeSpan(run.size), start);
                span(new ForegroundColorSpan(run.color), start);
                if (run.background != Color.TRANSPARENT) {
                    span(new BackgroundColorSpan(run.background), start);
                }
                if (run.underline) {
                    span(new UnderlineSpan(), start);
                }
                if (run.strike) {
                    span(new StrikethroughSpan(), start);
                }
                if (href != null) {
                    hasLinks = true;
                    span(new MessageLinkSpan(href), start);
                }
            }

            private void span(Object style, int start) {
                value.setSpan(style, start, value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }
}
