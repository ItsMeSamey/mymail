package org.smallthingz.blitz;

import android.content.Context;
import android.content.res.Configuration;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewParent;
import android.widget.ScrollView;
import android.widget.TableRow;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Objects;

/** Raw HTML message view with an attachment resolver and a separate opt-in picture delegate. */
public class MessageBodyView extends EmailHtmlView {
    private static final int MAX_MESSAGE_IMAGE_BYTES = 16 * 1024 * 1024;
    // Dispatch tags returned by the native request planner.
    private static final int LOAD_RETAINED_WIRE = 1, LOAD_TRANSFER = 2;
    private static final int RENDER_DIRECT = 0, RENDER_UNSUPPORTED = 1;

    @FunctionalInterface
    public interface ImageProvider {
        InputStream open(String source) throws IOException;
    }

    @FunctionalInterface
    public interface RenderListener {
        void onFinished(Throwable error);
    }

    @FunctionalInterface
    protected interface SourceProjection {
        String layoutSource();
        default String selectedSource() { return layoutSource(); }
    }

    /** A selected caller that can match its current source to a committed projection. */
    protected interface LayoutProjection extends SourceProjection {
        LayoutWire previousWire();
        default LayoutWire previousWire(int width, int height, float density, boolean dark) {
            return previousWire();
        }
        LayoutHandoff beginHandoff();
    }

    protected interface LayoutHandoff {
        void stage(LayoutWire wire);
        LayoutWire take();
    }

    /** Available only inside the successful current native listener for the originally supplied source. */
    protected final native LayoutWire committingLayoutWire(String source);

    /** Drop optional output when the selected owner, consent or active width changes. */
    protected final void discardLayoutHandoff() {
        if (message != null) message.takeWire();
    }

    private native void cancelRequestState();
    private native boolean grantPictureConsent();
    private native Runnable takeDeferredPictures();
    private native void initializeRequest(Request request, boolean blockRemote,
            PlainLayoutTransfer<Document> transfer, boolean preview);
    private native void finish(Request request, Throwable error);
    private native int loadMode(Request request, PlainLayoutTransfer.Viewport viewport, boolean allowRemote);
    private native boolean needsTableWindow(Request request, Document document);
    private native int renderMode(Request request, Document document, boolean allowSpans, boolean needsWindow,
            boolean fit);
    private native boolean shouldOfferPreview(Request request, PlainLayoutTransfer.Viewport viewport);
    private native boolean shouldNotifyWindowLost(Request request, Throwable error);

    private final MailRenderWork documentWork = MailRenderWork.forDocuments();
    private Request message;
    private Submission submission;
    private boolean picturesAllowed;
    private Runnable deferredPictures;
    private boolean dark;
    private int widthUsed;
    private long generation;

    /** Whether this focus candidate belongs to a currently mounted virtual table row. */
    public static boolean isWindowedTableRowChild(View candidate) {
        boolean row = false;
        for (View view = candidate; view != null; ) {
            if (view instanceof TableRow) row = true;
            if (view instanceof TableViewport) return row && view.isAttachedToWindow() && view.isShown();
            if (view instanceof MessageBodyView || view instanceof ScrollView) return false;
            ViewParent parent = view.getParent();
            view = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    public MessageBodyView(Context context) {
        this(context, null);
    }

    public MessageBodyView(Context context, AttributeSet attrs) {
        super(context, attrs);
        int mode = context.getResources().getConfiguration().uiMode;
        dark = (mode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    public void configure(boolean useDarkMode, int textZoom) {
        dark = useDarkMode;
        setTextZoom(textZoom);
        render();
    }

    /** Grant permission for the current message. Repeated grants do no work. */
    public void showPictures() {
        if (submission != null) {
            submission.pictureGrant = true;
            return;
        }
        if (message == null || !grantPictureConsent()) return;
        startDeferredIfAllowed();
    }

    /** Both providers run on a worker. Consent is always supplied for this new message. */
    public void displayHtmlContent(String html, boolean blockRemote, ImageProvider inline,
            ImageProvider remote, RenderListener listener) {
        displayProjectedHtmlContent(html, blockRemote, inline, remote, listener, null);
    }

    /** Capture a request-scoped immutable recipe at submission and resolve it on the existing worker. */
    protected final void displayProjectedHtmlContent(String html, boolean blockRemote, ImageProvider inline,
            ImageProvider remote, RenderListener listener, SourceProjection projection) {
        displayPlainTransfer(html, blockRemote, inline, remote, listener, projection, null, false);
    }

    protected final void displayPlainTransfer(String html, boolean blockRemote, ImageProvider inline,
            ImageProvider remote, RenderListener listener, SourceProjection projection,
            PlainLayoutTransfer<Document> transfer, boolean preview) {
        clearMessage();
        submission = new Submission(new Request(html, inline, remote, listener, projection), blockRemote, transfer, preview);
        render();
    }

    public void clearMessage() {
        retireMessage();
        clearDocument();
    }

    @Override public void setDocument(Document document, Map<String, byte[]> images) {
        Objects.requireNonNull(document, "document");
        retireMessage();
        super.setDocument(document, images);
    }

    private void retireMessage() {
        cancelRender();
        submission = null;
        message = null;
        picturesAllowed = false;
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width > 0 && width != widthUsed) {
            render();
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        render();
    }

    @Override protected void onDetachedFromWindow() {
        cancelRender();
        super.onDetachedFromWindow();
    }

    private void cancelRender() {
        if (message != null) cancelRequestState();
        else generation++;
        documentWork.cancel();
        work.cancel();
    }

    private void render() {
        if ((message == null && submission == null) || !isAttachedToWindow() || getWidth() <= 0) {
            return;
        }
        if (submission != null && !applySubmission(submission)) return;
        cancelRender();
        Request request = message;
        long token = generation;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = getWidth();
        int height = metrics.heightPixels;
        boolean useDark = dark;
        boolean allowRemote = picturesAllowed;
        widthUsed = width;
        final boolean fit = fitsWidth();
        PlainLayoutTransfer.Viewport viewport = request.transfer == null || allowRemote ? null :
                new PlainLayoutTransfer.Viewport(getWindowToken(), width, height, metrics.density, useDark, fit,
                        getResources().getConfiguration());
        boolean selectedTableHost = request.projection != null && useWindowedTables();
        boolean allowSpans = selectedTableHost && !request.preview && fit && hasExtendedTableFallback();
        boolean readSelectedWire = selectedTableHost && request.projection instanceof LayoutProjection && !allowRemote;
        final LayoutHandoff handoff = readSelectedWire ? ((LayoutProjection) request.projection).beginHandoff() : null;
        request.handoff = handoff;
        documentWork.submit(new Runnable() {
            @Override public void run() {
                load(request, token, width, height, useDark, allowRemote, fit, viewport, readSelectedWire, handoff, allowSpans);
            }
        });
    }

    // Do not resolve the native library before the view has a usable platform surface.
    private boolean applySubmission(Submission pending) {
        try {
            ViewTree.Library.ensureLoaded();
            initializeRequest(pending.request, pending.blockRemote, pending.transfer, pending.preview);
        } catch (LinkageError unavailable) {
            cancelRender();
            widthUsed = getWidth();
            long token = generation;
            documentWork.submit(() -> post(() -> {
                if (generation != token || submission != pending) return;
                submission = null;
                RenderListener listener = pending.request.listener;
                if (listener != null) {
                    UnsupportedDocumentException fallback = new UnsupportedDocumentException("Native document layout unavailable");
                    fallback.initCause(unavailable);
                    listener.onFinished(fallback);
                }
            }));
            return false;
        }
        submission = null;
        if (pending.pictureGrant) grantPictureConsent();
        return true;
    }

    private static final class Submission {
        final Request request;
        final boolean blockRemote;
        final PlainLayoutTransfer<Document> transfer;
        final boolean preview;
        boolean pictureGrant;

        Submission(Request request, boolean blockRemote, PlainLayoutTransfer<Document> transfer, boolean preview) {
            this.request = request;
            this.blockRemote = blockRemote;
            this.transfer = transfer;
            this.preview = preview;
        }
    }

    /** Override only when the host can display the complete source in another interactive renderer. */
    protected boolean hasExtendedTableFallback() { return false; }

    /** Selected hosts that can replace a committed table after a configuration change may opt in. */
    protected boolean useWindowedTables() { return false; }
    protected void onWindowedTableLost(UnsupportedDocumentException error) {}

    private void load(Request request, long token, int width, int height, boolean useDark, boolean allowRemote, boolean fit,
            PlainLayoutTransfer.Viewport viewport, boolean readSelectedWire, LayoutHandoff handoff, boolean allowSpans) {
        try {
            String projected = request.source(allowSpans);
            final Document document;
            LayoutWire retained = null;
            int mode = loadMode(request, viewport, allowRemote);
            if (mode == LOAD_RETAINED_WIRE) {
                float density = getResources().getDisplayMetrics().density;
                LayoutWire wire = readSelectedWire ? ((LayoutProjection) request.projection).previousWire(width, height, density, useDark) : null;
                if (wire == null || !wire.matches(width, height, density, useDark)) {
                    wire = LayoutWire.prepare(projected, width, height, density, useDark);
                }
                document = wire.decode();
                if (wire.retainedBytes() <= LayoutWire.MAX_RETAINED_BYTES) retained = wire;
            } else if (mode == LOAD_TRANSFER) {
                document = request.transfer.takeOrPrepare(projected, viewport, new java.util.function.Supplier<Document>() {
                    @Override public Document get() { return prepare(getContext(), projected, width, height, useDark, allowSpans); }
                });
            } else {
                document = prepare(getContext(), projected, width, height, useDark, allowSpans);
            }
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            final boolean needsWindow = needsTableWindow(request, document);
            FirstFrame first = new FirstFrame(request, document, token, projected, viewport);
            if ((needsWindow || document.spans != null) && retained != null && handoff != null) handoff.stage(retained);
            post(new Runnable() {
                @Override public void run() {
                    if (generation != token) return;
                    switch (renderMode(request, document, allowSpans, needsWindow, fit)) {
                        case RENDER_DIRECT: first.start(allowRemote, fit); return;
                        case RENDER_UNSUPPORTED: first.unsupported(); return;
                        default: break;
                    }
                    final TableWitnessClasses metrics = snapshotTableMetrics(document);
                    documentWork.submit(new Runnable() {
                        @Override public void run() {
                            try {
                                TablePlan plan = document.windowedTablePlan();
                                if (plan == null || !plan.classify(metrics)) {
                                    throw UnsupportedDocumentException.tableBudgetExceeded();
                                }
                                post(new Runnable() {
                                    @Override public void run() {
                                        if (generation != token) return;
                                        if (!useWindowedTables()) {
                                            first.unsupported();
                                            return;
                                        }
                                        first.plan = plan;
                                        first.start(allowRemote, fit);
                                    }
                                });
                            } catch (RuntimeException | LinkageError error) {
                                failOnMain(request, token, error);
                            }
                        }
                    });
                }
            });
        } catch (RuntimeException | LinkageError error) {
            failOnMain(request, token, error);
        }
    }

    private void loadPictures(Request request, Document document, long token, FirstFrame first,
            boolean allowRemote, boolean fit) {
        try {
            Images resources = new Images(request, document, getResources().getDisplayMetrics().density, fit);
            for (int id = 1; id < document.images.length; id++) {
                if (Thread.currentThread().isInterrupted() || resources.remaining == 0) break;
                resources.load(id, allowRemote);
            }
            if (resources.loadedCount > 0) first.readyImages = resources.decoded.pictures.clone();
            post(new Runnable() {
                @Override public void run() {
                    if (generation != token) return;
                    if (resources.loadedCount > 0 && !first.includedImages) updatePictures(document, resources.decoded.pictures);
                    if (resources.deferredCount == 0) {
                        finishPictures(document);
                        return;
                    }
                    deferredPictures = new Runnable() {
                        @Override public void run() { loadDeferred(token, document, resources); }
                    };
                    if (picturesAllowed) startDeferredIfAllowed();
                    else onRemotePicturesBlocked();
                }
            });
        } catch (RuntimeException | LinkageError error) {
            failOnMain(request, token, error);
        }
    }

    private void failOnMain(Request request, long token, Throwable error) {
        post(new Runnable() {
            @Override public void run() {
                if (generation != token) return;
                if (shouldNotifyWindowLost(request, error)) {
                    request.takeWire();
                    onWindowedTableLost((UnsupportedDocumentException)error);
                } else finish(request, error);
            }
        });
    }

    private final class FirstFrame implements Runnable, TableViewport.Listener {
        TablePlan plan;
        boolean committed;
        private final Request request;
        private final Document document;
        private final long token;
        // The worker publishes the complete initial batch. Only the UI thread reads includedImages.
        volatile MailImageBatch.Picture[] readyImages;
        boolean includedImages;

        private final String projected;
        private final PlainLayoutTransfer.Viewport viewport;

        FirstFrame(Request request, Document document, long token, String projected, PlainLayoutTransfer.Viewport viewport) {
            this.projected = viewport == null ? null : projected;
            this.viewport = viewport;
            this.request = request;
            this.document = document;
            this.token = token;
        }

        void start(final boolean allowRemote, final boolean fit) {
            if (document.images.length > 1) {
                work.submit(new Runnable() {
                    @Override public void run() { loadPictures(request, document, token, FirstFrame.this, allowRemote, fit); }
                });
            }
            run();
        }

        @Override public void ready() {
            if (generation != token || committed) return;
            if (document.spans != null && !useWindowedTables()) {
                unsupported();
                return;
            }
            committed = true;
            request.committedSpan = document.spans != null;
            request.committingWire = request.takeWire();
            try {
                finish(request, null);
            } finally {
                request.committingWire = null;
            }
        }

        @Override public void unsupported() {
            if (generation != token) return;
            request.takeWire();
            UnsupportedDocumentException error = document.spans == null ? UnsupportedDocumentException.tableBudgetExceeded()
                    : UnsupportedDocumentException.tableRowSpan();
            if (committed || request.listener == null) onWindowedTableLost(error);
            else finish(request, error);
        }

        @Override public void run() {
            if (generation != token) return;
            MailImageBatch.Picture[] images = readyImages;
            includedImages = images != null;
            boolean needsGeometry = plan != null || document.spans != null;
            displayDocument(document, images, plan, needsGeometry ? this : null);
            if (shouldOfferPreview(request, viewport)) {
                request.transfer.offer(projected, viewport, document, document.images.length == 1);
            }
            if (!needsGeometry) ready();
        }
    }

    /** The current document contains remote pictures waiting for consent. Called on the UI thread. */
    protected void onRemotePicturesBlocked() {}

    private void startDeferredIfAllowed() {
        Runnable pending = takeDeferredPictures();
        if (pending != null) work.submit(pending);
    }

    private void loadDeferred(long token, Document document, Images resources) {
        int previous = resources.loadedCount;
        for (int i = 0; i < resources.deferredCount; i++) {
            if (Thread.currentThread().isInterrupted() || resources.remaining == 0) break;
            resources.readDeferred(resources.deferred[i]);
        }
        post(new Runnable() {
            @Override public void run() {
                if (generation != token) return;
                if (resources.loadedCount != previous) updatePictures(document, resources.decoded.pictures);
                finishPictures(document);
            }
        });
    }

    /** Off-screen print layout uses the same document, image limits, and consent policy as the reader. */
    public static final class PrintContent {
        private final Document document;
        private final MailImageBatch.Picture[] images;

        private PrintContent(Document document, MailImageBatch.Picture[] images) {
            this.document = document;
            this.images = images;
        }

        /** Apply on the UI thread before measuring and drawing the pages. */
        public void applyTo(EmailHtmlView view) {
            view.displayDocument(document, images);
            view.finishPictures(document);
        }
    }

    public static PrintContent prepareForPrint(Context context, String html, int width, int height,
            ImageProvider inline, ImageProvider approvedRemote) {
        Document doc = prepare(context, html, width, height, false);
        if (doc.images.length == 1) return new PrintContent(doc, null);
        Images resources = new Images(new Request(html, inline, approvedRemote, null, null), doc,
                context.getResources().getDisplayMetrics().density, true);
        for (int i = 1; i < doc.images.length && resources.remaining > 0; i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            resources.load(i, approvedRemote != null);
        }
        return new PrintContent(doc, resources.decoded.pictures);
    }

    private static class Request {
        final String html;
        final ImageProvider inline;
        final ImageProvider remote;
        RenderListener listener;
        PlainLayoutTransfer<Document> transfer;
        boolean preview;
        // A resize may decline a previously mounted table when CSS media queries change.
        boolean committedSpan;
        LayoutWire committingWire;
        LayoutHandoff handoff;

        native LayoutWire takeWire();
        final SourceProjection projection;

        Request(String html, ImageProvider inline, ImageProvider remote, RenderListener listener, SourceProjection projection) {
            this.projection = projection;
            this.html = html;
            this.inline = inline;
            this.remote = remote;
            this.listener = listener;
        }

        native String source(boolean allowSpans);
    }

    private static final class Images {
        final Request request;
        final Document document;
        final MailImageBatch decoded;
        int loadedCount, deferredCount;
        char[] deferred;
        byte[] buffer;
        int remaining = MAX_MESSAGE_IMAGE_BYTES;

        Images(Request request, Document document, float density, boolean fit) {
            this.request = request;
            this.document = document;
            decoded = new MailImageBatch(document, density, fit);
        }

        native void load(int id, boolean allowRemote);
        native void readDeferred(int id);
    }
}
