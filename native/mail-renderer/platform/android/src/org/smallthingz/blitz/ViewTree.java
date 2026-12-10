package org.smallthingz.blitz;

import java.io.IOException;

/** Android carriers for the bounded native mail projection in view.rs. */
final class ViewTree {
    static final int BLOCK = 0, INLINE = 1, CONTENTS = 2, ROW = 3, ROW_REVERSE = 4,
            COLUMN_REVERSE = 5, TABLE = 6, TABLE_GROUP = 7, TABLE_ROW = 8, TABLE_CELL = 9, SPAN_TABLE = 10;
    static final int GENERIC = 0, LINK = 1, IMAGE = 2, BREAK = 3, RULE = 4, LIST_ITEM = 5;
    static final int CENTER = 1, LEFT = 2, RIGHT = 3, JUSTIFY = 4, END = 5;
    static final int PRESERVE = 1, BREAKS = 2, SPACES = 3;

    static final class Library {
        static {
            System.loadLibrary("blitz_android_host");
            SchedulerGate.markLoaded();
        }
        static void ensureLoaded() {}

        // Reading this separately initialized class does not load the library
        // or initialize the renderer/carriers during cold UI task admission.
        static final class SchedulerGate {
            private static volatile boolean ready;

            static boolean ready() { return ready; }

            private static void markLoaded() {
                try {
                    ready = schedulerAbiVersion() == 1;
                } catch (UnsatisfiedLinkError olderRenderer) {
                    ready = false;
                }
            }

            private static native int schedulerAbiVersion();
        }
    }

    static { Library.ensureLoaded(); }

    final Element body;
    final int version;
    final Spans spans;
    final float[] fixedWidths;
    // Dense one-based IDs in display order.
    final String[] images;
    final int interactiveTableParts;

    static ViewTree read(byte[] bytes) throws IOException { return read(bytes, 0); }

    static native ViewTree read(byte[] bytes, int canvas) throws IOException;

    private ViewTree(Element body, int version, Spans spans, float[] fixedWidths,
            String[] images, int interactiveTableParts) {
        this.body = body;
        this.version = version;
        this.spans = spans;
        this.fixedWidths = fixedWidths;
        this.images = images;
        this.interactiveTableParts = interactiveTableParts;
    }

    static final class Spans {
        final int rows, columns;
        final byte[] places;
        final float gapX, gapY;
        final Element[] cells;

        private Spans(int rows, int columns, byte[] places, float gapX, float gapY, Element[] cells) {
            this.rows = rows;
            this.columns = columns;
            this.places = places;
            this.gapX = gapX;
            this.gapY = gapY;
            this.cells = cells;
        }
    }

    static final class Element {
        final byte tag, kind, colspan, blockImageAlign, cellImageVertical, inlineTrackSpacing, tableBoxAlign;
        final boolean autoArtworkColumn, hasPositionedBlocks;
        final float inlineLinkRadius;
        final char image;
        final String lang, alt, href;
        final Style style;
        final int textColor;
        final Object[] children;

        private Element(byte tag, byte kind, byte colspan, byte blockImageAlign, byte cellImageVertical,
                byte inlineTrackSpacing, byte tableBoxAlign, boolean autoArtworkColumn, boolean hasPositionedBlocks,
                float inlineLinkRadius, char image, String lang, String alt, String href, Style style,
                int textColor, Object[] children) {
            this.tag = tag;
            this.kind = kind;
            this.colspan = colspan;
            this.blockImageAlign = blockImageAlign;
            this.cellImageVertical = cellImageVertical;
            this.inlineTrackSpacing = inlineTrackSpacing;
            this.tableBoxAlign = tableBoxAlign;
            this.autoArtworkColumn = autoArtworkColumn;
            this.hasPositionedBlocks = hasPositionedBlocks;
            this.inlineLinkRadius = inlineLinkRadius;
            this.image = image;
            this.lang = lang;
            this.alt = alt;
            this.href = href;
            this.style = style;
            this.textColor = textColor;
            this.children = children;
        }

        byte horizontalBoxAlign() { return tableBoxAlign != 0 ? tableBoxAlign : blockImageAlign; }

        boolean inline() { return kind == INLINE || kind == CONTENTS; }
    }

    static final class Style {
        final String font;
        final short format;
        final int color, background, borderColor;
        final float size, weight, lineHeight, marginLeft, marginTop, marginRight, marginBottom,
                padLeft, padTop, padRight, padBottom, width, height, border;

        int align() { return (format >> 4) & 7; }
        int space() { return format >> 7; }

        private Style(String font, short format, int color, int background, int borderColor, float size,
                float weight, float lineHeight, float marginLeft, float marginTop, float marginRight,
                float marginBottom, float padLeft, float padTop, float padRight, float padBottom,
                float width, float height, float border) {
            this.font = font;
            this.format = format;
            this.color = color;
            this.background = background;
            this.borderColor = borderColor;
            this.size = size;
            this.weight = weight;
            this.lineHeight = lineHeight;
            this.marginLeft = marginLeft;
            this.marginTop = marginTop;
            this.marginRight = marginRight;
            this.marginBottom = marginBottom;
            this.padLeft = padLeft;
            this.padTop = padTop;
            this.padRight = padRight;
            this.padBottom = padBottom;
            this.width = width;
            this.height = height;
            this.border = border;
        }
    }
}
