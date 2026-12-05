package org.smallthingz.blitz;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Bounded native mail projection in view.rs. */
final class ViewTree {
    static final int BLOCK = 0, INLINE = 1, CONTENTS = 2, ROW = 3, ROW_REVERSE = 4,
            COLUMN_REVERSE = 5, TABLE = 6, TABLE_GROUP = 7, TABLE_ROW = 8, TABLE_CELL = 9, SPAN_TABLE = 10;
    static final int GENERIC = 0, LINK = 1, IMAGE = 2, BREAK = 3, RULE = 4, LIST_ITEM = 5;
    static final int CENTER = 1, LEFT = 2, RIGHT = 3, JUSTIFY = 4, END = 5;
    static final int PRESERVE = 1, BREAKS = 2, SPACES = 3;
    private static final int ALL_STYLE = (1 << 19) - 1;
    private static final Object[] EMPTY = {};
    private static final String[] GENERIC_FONTS = {"sans-serif", "serif", "monospace", "cursive", "fantasy"};

    final Element body;
    final int version;
    Spans spans;
    // Scratch for fixed block widths, accumulated during the existing bounded decode.
    final float[] fixedWidths = new float[65];
    // Dense one-based IDs follow first display occurrence, including repeated image sources.
    final String[] images;
    private final String[] sortedImages;
    private final char[] imageIds;
    private int imageCount;
    private final String[] fonts;
    private final byte[] bytes;
    private int pos, limit;
    private int remainingNodes = 10_000;
    int interactiveTableParts;

    static ViewTree read(byte[] bytes) throws IOException { return read(bytes, 0); }

    static ViewTree read(byte[] bytes, int canvas) throws IOException { return new ViewTree(bytes, canvas); }

    private ViewTree(byte[] bytes, int canvas) throws IOException {
        this.bytes = bytes;
        limit = bytes.length;
        version = u8();
        if (version != 2 && version != 3) throw invalid();
        int trailer = word();
        if (trailer <= pos || trailer > limit) throw invalid();
        int root = pos;
        pos = trailer;
        fonts = dictionary(GENERIC_FONTS.length);
        System.arraycopy(GENERIC_FONTS, 0, fonts, 0, GENERIC_FONTS.length);
        sortedImages = dictionary(1);
        if (pos != limit) throw invalid();
        images = new String[sortedImages.length];
        images[0] = "";
        imageIds = new char[images.length];
        pos = root;
        limit = trailer;
        int record = u8();
        body = record == 0 ? null : element(record, 0, null, null, canvas);
        if (pos != limit || imageCount != images.length - 1 || (version == 3 && spans == null)) throw invalid();
        if (spans != null) {
            boolean direct = false;
            if (body != null) for (Object item : body.children) {
                if (item instanceof Element && ((Element)item).kind == SPAN_TABLE) direct = true;
            }
            if (!direct) throw invalid();
        }
    }

    private static IOException invalid() { return new IOException("Invalid native mail projection"); }

    private int u8() throws IOException {
        if (pos == limit) throw invalid();
        return bytes[pos++] & 255;
    }

    private int u16() throws IOException {
        if (limit - pos < 2) throw invalid();
        int i = pos;
        pos += 2;
        return (bytes[i] & 255) << 8 | bytes[i + 1] & 255;
    }

    private int word() throws IOException {
        if (limit - pos < 4) throw invalid();
        int i = pos;
        pos += 4;
        return bytes[i] << 24 | (bytes[i + 1] & 255) << 16 | (bytes[i + 2] & 255) << 8 | bytes[i + 3] & 255;
    }

    private String string() throws IOException {
        int size = word();
        if (size < 0 || size > limit - pos) throw invalid();
        String result = new String(bytes, pos, size, StandardCharsets.UTF_8);
        pos += size;
        return result;
    }

    private String[] dictionary(int reserved) throws IOException {
        int count = u16();
        if (count > remainingNodes || count > (limit - pos) / 4) throw invalid();
        String[] names = new String[reserved + count];
        for (int i = reserved; i < names.length; i++) names[i] = string();
        return names;
    }

    private char image() throws IOException {
        int id = u16();
        if (id == 0 || id >= imageIds.length) throw invalid();
        if (imageIds[id] == 0) {
            imageIds[id] = (char) ++imageCount;
            images[imageCount] = sortedImages[id];
        }
        return imageIds[id];
    }

    private Style style(Style parent) throws IOException {
        int mask = 0;
        for (int shift = 0; shift <= 14; shift += 7) {
            int bits = u8();
            mask |= (bits & 127) << shift;
            if (bits < 128) {
                if (mask > ALL_STYLE || (parent == null && mask != ALL_STYLE)) throw invalid();
                return mask == 0 ? parent : new Style(this, mask, parent);
            }
        }
        throw invalid();
    }

    private Element element(int record, int depth, Style parent, Style previous, int backdrop) throws IOException {
        if ((record & 0x80) == 0 || --remainingNodes < 0 || depth > 64) throw invalid();
        return new Element(this, record, depth, parent, previous, backdrop);
    }

    static final class Spans {
        final int rows, columns;
        final byte[] places;
        final float gapX, gapY;
        final Element[] cells;

        Spans(ViewTree tree) throws IOException {
            rows = tree.u8();
            columns = tree.u8();
            int count = tree.u16();
            gapX = Float.intBitsToFloat(tree.word());
            gapY = Float.intBitsToFloat(tree.word());
            if (rows < 1 || rows > 64 || columns < 1 || columns > 32 || count < 1 || count > 256
                    || !(gapX >= 0 && gapX <= 32 && gapY >= 0 && gapY <= 32)) throw invalid();
            places = new byte[count * 3];
            cells = new Element[count];
            int[] occupied = new int[rows];
            boolean spanning = false;
            for (int i = 0; i < places.length; i += 3) {
                int row = tree.u8(), col = tree.u8(), height = tree.u8();
                if (row >= rows || col >= columns || height == 0 || height > rows - row) throw invalid();
                int mask = 1 << col;
                for (int at = row; at < row + height; at++) {
                    if ((occupied[at] & mask) != 0) throw invalid();
                    occupied[at] |= mask;
                }
                places[i] = (byte)row;
                places[i + 1] = (byte)col;
                places[i + 2] = (byte)height;
                spanning |= height > 1;
            }
            if (!spanning) throw invalid();
        }

        void bind(Element table) throws IOException {
            int[] cursor = {0, 0};
            rows(table, cursor);
            if (cursor[0] != rows || cursor[1] != cells.length) throw invalid();
        }

        private void rows(Element parent, int[] cursor) throws IOException {
            for (Object child : parent.children) {
                if (child instanceof String && ((String)child).trim().isEmpty()) continue;
                if (!(child instanceof Element)) throw invalid();
                Element el = (Element)child;
                if (el.kind == TABLE_GROUP && parent.kind == SPAN_TABLE) {
                    rows(el, cursor);
                } else if (el.kind == TABLE_ROW) {
                    int col = -1;
                    for (Object item : el.children) {
                        if (item instanceof String && ((String)item).trim().isEmpty()) continue;
                        if (!(item instanceof Element)) throw invalid();
                        Element cell = (Element)item;
                        int i = cursor[1]++;
                        if (i >= cells.length || cell.kind != TABLE_CELL || cell.colspan != 1 ||
                                places[3 * i] != cursor[0] || places[3 * i + 1] <= col) throw invalid();
                        for (Object part : cell.children) if (!(part instanceof String)) throw invalid();
                        col = places[3 * i + 1];
                        cells[i] = cell;
                    }
                    if (col == -1) throw invalid();
                    cursor[0]++;
                } else throw invalid();
            }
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

        private Element(ViewTree tree, int record, int depth, Style parent, Style previous, int backdrop) throws IOException {
            tag = (byte) ((record >> 4) & 7);
            kind = (byte) (record & 15);
            int attrs = tree.u8();
            if (tag > LIST_ITEM || kind > SPAN_TABLE) throw invalid();
            if (kind == SPAN_TABLE) {
                if (tree.version != 3 || tree.spans != null || tag != GENERIC) throw invalid();
                tree.spans = new Spans(tree);
            }
            if (kind == TABLE_ROW || kind == TABLE_CELL) tree.interactiveTableParts++;
            lang = (attrs & 1) != 0 ? tree.string() : "";
            image = (attrs & 2) != 0 ? tree.image() : 0;
            alt = (attrs & 4) != 0 ? tree.string() : "";
            href = (attrs & 8) != 0 ? tree.string() : "";
            int span = (attrs & 16) != 0 ? tree.u8() : 1;
            if (span < 1 || span > 32) throw invalid();
            colspan = (byte) span;
            inlineLinkRadius = (attrs & 64) == 0 ? Float.NaN : Float.intBitsToFloat(tree.word());
            if ((attrs & 64) != 0 && (kind != INLINE || tag != LINK || href.isEmpty()
                    || !(inlineLinkRadius >= 0 && inlineLinkRadius <= 65535))) throw invalid();
            int imagePlacement = (attrs & 128) == 0 ? 0 : tree.u8();
            boolean positionedTable = (attrs & 128) != 0 && kind == TABLE && tag == GENERIC;
            if (positionedTable && (imagePlacement < 65 || imagePlacement > 67)) throw invalid();
            tableBoxAlign = (byte) (positionedTable ? imagePlacement - 64 : 0);
            boolean inlineTrack = (attrs & 128) != 0 && tag == IMAGE && kind == INLINE;
            if (inlineTrack && (imagePlacement < 32 || imagePlacement > 63 || image == 0 || alt.isEmpty())) throw invalid();
            inlineTrackSpacing = (byte) (inlineTrack ? imagePlacement - 32 : -1);
            if (inlineTrack || positionedTable) imagePlacement = 0;
            blockImageAlign = (byte) (imagePlacement & 3);
            cellImageVertical = (byte) ((imagePlacement >>> 2) & 3);
            autoArtworkColumn = (imagePlacement & 16) != 0;
            if ((attrs & 128) != 0 && !inlineTrack && !positionedTable && (tag != IMAGE || kind != BLOCK || blockImageAlign < CENTER
                    || blockImageAlign > RIGHT || cellImageVertical > 2 || imagePlacement > 31)) throw invalid();
            style = (attrs & 32) != 0 ? previous : tree.style(parent);
            if (style == null || (horizontalBoxAlign() != 0 && !(style.width > 0 && style.width <= 65535))) throw invalid();
            int painted = backdrop == 0 ? 0 : ReaderTextContrast.over(style.background, backdrop);
            textColor = style.size > 0 ? ReaderTextContrast.foreground(style.color, painted) : style.color;
            int count = tree.u16();
            if (count > tree.remainingNodes || (count != 0 && depth == 64)) throw invalid();
            children = count == 0 ? EMPTY : new Object[count];
            Style siblingStyle = null;
            float childrenWidth = 0;
            boolean positionedBlock = false;
            boolean horizontal = kind == ROW || kind == ROW_REVERSE || kind == TABLE_ROW;
            for (int i = 0; i < count; i++) {
                int child = tree.u8();
                if (child == 1) {
                    if (--tree.remainingNodes < 0) throw invalid();
                    children[i] = tree.string();
                } else {
                    Element el = tree.element(child, depth + 1, style, siblingStyle, painted);
                    siblingStyle = el.style;
                    children[i] = el;
                    positionedBlock |= el.horizontalBoxAlign() != 0;
                    float width = tree.fixedWidths[depth + 1];
                    childrenWidth = horizontal ? childrenWidth + width : Math.max(childrenWidth, width);
                }
            }
            hasPositionedBlocks = positionedBlock;
            if (kind == SPAN_TABLE) tree.spans.bind(this);
            float declared = style.width > 0 ? style.width : 0;
            float occupied = Math.max(declared, childrenWidth + style.padLeft + style.padRight + 2 * style.border);
            tree.fixedWidths[depth] = Math.min(65535, Math.max(0, occupied + style.marginLeft + style.marginRight));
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

        private Style(ViewTree tree, int mask, Style parent) throws IOException {
            if ((mask & (1 << 18)) != 0) {
                int id = tree.u16();
                if (id >= tree.fonts.length) throw invalid();
                font = tree.fonts[id];
            } else {
                font = parent.font;
            }
            format = (mask & (1 << 17)) != 0 ? (short) tree.u16() : parent.format;
            if ((format & ~511) != 0 || align() > END) throw invalid();
            color = (mask & (1 << 0)) != 0 ? tree.word() : parent.color;
            background = (mask & (1 << 1)) != 0 ? tree.word() : parent.background;
            borderColor = (mask & (1 << 2)) != 0 ? tree.word() : parent.borderColor;
            size = (mask & (1 << 3)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.size;
            weight = (mask & (1 << 4)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.weight;
            lineHeight = (mask & (1 << 5)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.lineHeight;
            marginLeft = (mask & (1 << 6)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.marginLeft;
            marginTop = (mask & (1 << 7)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.marginTop;
            marginRight = (mask & (1 << 8)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.marginRight;
            marginBottom = (mask & (1 << 9)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.marginBottom;
            padLeft = (mask & (1 << 10)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.padLeft;
            padTop = (mask & (1 << 11)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.padTop;
            padRight = (mask & (1 << 12)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.padRight;
            padBottom = (mask & (1 << 13)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.padBottom;
            width = (mask & (1 << 14)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.width;
            height = (mask & (1 << 15)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.height;
            border = (mask & (1 << 16)) != 0 ? Float.intBitsToFloat(tree.word()) : parent.border;
        }
    }
}
