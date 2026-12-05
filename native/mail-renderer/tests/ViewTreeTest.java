package org.smallthingz.blitz;

import org.smallthingz.blitz.ViewTree.Element;

public final class ViewTreeTest {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("tokens")) {
            String[] names = new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII).split(" ");
            for (int i = 0; i < names.length; i++) check(MailDom.token(names[i]) == 128 + i, "token " + names[i]);
            return;
        }
        if (args[0].equals("parse")) {
            String html = new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            try {
                System.out.write(MailDom.parse(html));
            } catch (IllegalArgumentException rejected) {
                System.exit(2);
            }
            return;
        }
        byte[] bytes = System.in.readAllBytes();
        if (args[0].equals("malformed")) {
            int offset = java.nio.ByteBuffer.wrap(bytes, 1, 4).getInt();
            for (int cut : new int[]{0, 1, 4, 5, offset, bytes.length - 1}) {
                reject(java.util.Arrays.copyOf(bytes, cut));
            }
            byte[] bad = bytes.clone();
            bad[5] = 127;
            reject(bad);
            bad = bytes.clone();
            bad[6] |= 32; // root cannot reuse a previous sibling
            reject(bad);
            bad = bytes.clone();
            bad[1] = -1;
            reject(bad);
            bad = bytes.clone();
            bad[offset] = 127;
            reject(bad);
            return;
        }
        ViewTree tree = ViewTree.read(bytes);
        Element body = tree.body;
        switch (args[0]) {
            case "span-itinerary": {
                ViewTree.Spans plan = tree.spans;
                check(tree.version == 3 && plan != null && plan.rows == 2 && plan.columns == 2, "span dimensions");
                check(plan.gapX == 2 && plan.gapY == 2, "CSS spacing");
                check(java.util.Arrays.equals(plan.places, new byte[]{0,0,2, 0,1,1, 1,1,1}), "source order");
                String[] labels = {"Tuesday", "Morning", "Afternoon"};
                for (int i = 0; i < labels.length; i++) {
                    check(plan.cells[i].children.length == 1 && labels[i].equals(plan.cells[i].children[0]),
                            "one real cell per occurrence");
                }
                byte[] wrongVersion = bytes.clone();
                wrongVersion[0] = 2;
                reject(wrongVersion);
                break;
            }
            case "nested-table-hints-360":
            case "nested-table-hints-600": {
                java.util.Map<String, Integer> cells = new java.util.TreeMap<>();
                nestedArtworkText(body, cells, new java.util.TreeMap<>());
                for (String text : new String[]{"nested", "row nested", "head nested", "rtl nested"}) {
                    check(cells.get(text) == 0, text + " resets to start");
                }
                check(cells.get("right") == ViewTree.RIGHT && cells.get("row right") == ViewTree.RIGHT, "local right");
                check(cells.get("authored") == ViewTree.CENTER && cells.get("css inherited") == ViewTree.CENTER, "CSS center");
                check(cells.get("logical end") == ViewTree.END, "cascade");
                check(cells.get("responsive") == (args[0].endsWith("600") ? ViewTree.RIGHT : 0), "media query");
                break;
            }
            case "artwork-nested-text": {
                java.util.Map<String, Integer> cells = new java.util.TreeMap<>();
                java.util.Map<String, Integer> images = new java.util.TreeMap<>();
                nestedArtworkText(body, cells, images);
                check(cells.get("nested ordinary center") == ViewTree.CENTER, "nested center survives");
                check(cells.get("nested ordinary right") == ViewTree.RIGHT, "nested right survives");
                check(images.get("mixed direct image") == ViewTree.RIGHT, "mixed text and image");
                check(images.get("next to a table") == ViewTree.LEFT, "mixed table scope uses ordinary inline alignment");
                break;
            }
            case "artwork-tracks": {
                java.util.Map<String, Boolean> actual = new java.util.TreeMap<>();
                artworkTracks(body, actual);
                check(actual.size() == 9, "all table constraints retained");
                for (String alt : new String[]{"auto", "zero attribute", "collapsed"}) {
                    check(Boolean.TRUE.equals(actual.get(alt)), alt);
                }
                for (String alt : new String[]{"fixed", "percent", "colgroup", "spacing override", "default HTML spacing", "definite"}) {
                    check(Boolean.FALSE.equals(actual.get(alt)), alt);
                }
                break;
            }
            case "artwork-360":
            case "artwork-411": {
                int[] expected = {1, 3, 2, 2, 3, 2, 2, args[0].equals("artwork-411") ? 3 : 2, 0, 0, 0, 0, 3};
                int count = 0;
                for (Object item : body.children) {
                    if (!(item instanceof Element)) continue;
                    if (((Element) item).kind == ViewTree.TABLE) {
                        Element row = first(first((Element) item));
                        int vertical = 0;
                        for (Object part : row.children) if (part instanceof Element) {
                            check(first((Element) part).cellImageVertical == new int[]{1,2,0}[vertical++], "cell vertical alignment");
                        }
                        check(vertical == 3, "all vertical artwork cases");
                        continue;
                    }
                    Element image = first((Element) item);
                    check(image.tag == ViewTree.IMAGE && image.blockImageAlign == expected[count++], image.alt);
                }
                check(count == expected.length, "all alignment cases");
                String raw = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
                String alt = "automatic center";
                int label = raw.indexOf(alt);
                check(label > 0, "public alt retained");
                for (int invalid : new int[]{0,4,12,127,255}) {
                    byte[] altered = bytes.clone();
                    altered[label + alt.length()] = (byte) invalid;
                    reject(altered);
                }
                break;
            }
            case "atomic-narrow":
            case "atomic-wide": {
                Element valid = findWithText(body, ViewTree.LINK, "valid");
                check(valid.inlineLinkRadius == 4 && valid.style.padTop == 12 && valid.style.padLeft == 20,
                        "computed inline-block padding and circular length radius");
                check(valid.href.equals("https://example.invalid/ok"), "link target");
                String raw = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
                int hrefAt = raw.indexOf(valid.href);
                check(hrefAt >= 6 && (bytes[hrefAt - 5] & 64) != 0, "typed field on genuine encoded link");
                for (float value : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY, 65536}) {
                    byte[] broken = bytes.clone();
                    java.nio.ByteBuffer.wrap(broken).putFloat(hrefAt + valid.href.length(), value);
                    reject(broken);
                }
                byte[] wrongTag = bytes.clone();
                wrongTag[hrefAt - 6] &= (byte) 0x8f;
                reject(wrongTag);
                for (String label : new String[]{"ordinary", "percent", "unequal", "elliptic", "dashed", "percentpad", "fixed", "denied"}) {
                    check(Float.isNaN(findWithText(body, ViewTree.LINK, label).inlineLinkRadius), label);
                }
                check(findWithText(body, ViewTree.LINK, "denied").href.isEmpty(), "source policy");
                Element responsive = findWithText(body, ViewTree.LINK, "responsive");
                check(args[0].equals("atomic-narrow") ? responsive.inlineLinkRadius == 4
                        : Float.isNaN(responsive.inlineLinkRadius), "viewport computed display");
                break;
            }
            case "narrow":
            case "wide":
                Element paragraph = first(first(body));
                check(paragraph.kind == ViewTree.BLOCK, "block paragraph");
                check(paragraph.style.size == (args[0].equals("narrow") ? 14 : 18), "media query size");
                check(paragraph.style.color == 0xff123456, "inherited color");
                check(((Element) paragraph.children[0]).style.weight == 700, "bold weight");
                Element span = findWithText(paragraph, ViewTree.GENERIC, "world 🧪");
                check(span.style.color == 0xffaa0022, "inline color");
                check("world 🧪".equals(span.children[0]), "Unicode inline text");
                break;
            case "table":
                Element table = first(body);
                check(table.style.width == -1, "table fills the parent");
                check(table.style.background == 0xff203040, "override legacy color");
                Element cell = first(first(first(table)));
                check(cell.colspan == 2, "column span");
                check(cell.style.align() == ViewTree.RIGHT, "legacy alignment");
                check("cid:attachment".equals(tree.images[findWithText(cell, ViewTree.IMAGE, "photo").image]), "inline attachment");
                check(tree.images[findWithText(cell, ViewTree.IMAGE, "missing").image].isEmpty(), "file source suppressed");
                check("https://example.org/".equals(findWithText(cell, ViewTree.LINK, "safe").href), "tap URL");
                check(findWithText(cell, ViewTree.LINK, "blocked").href.isEmpty(), "active URL suppressed");
                check("data:image/png;base64,AA==".equals(tree.images[findWithText(cell, ViewTree.IMAGE, "embedded").image]),
                        "embedded raster");
                check(tree.images[findWithText(cell, ViewTree.IMAGE, "discarded vector").image].isEmpty(), "embedded SVG suppressed");
                check("https://example.org/picture.png".equals(tree.images[findWithText(cell, ViewTree.IMAGE, "optional picture").image]),
                        "remote source remains available to host policy");
                check("tel:+15550100".equals(findWithText(cell, ViewTree.LINK, "phone").href), "telephone link");
                break;
            case "visible":
                check(body.children.length == 1, "inert content omitted");
                check("visible".equals(first(body).children[0]), "displayed paragraph");
                break;
            case "hidden":
                check(body == null, "hidden body");
                break;
            case "units":
                Element contents = first(body);
                check(contents.kind == ViewTree.CONTENTS, "display contents");
                for (Object item : contents.children) {
                    if (item instanceof Element) {
                        Element p = (Element) item;
                        check(p.style.size == 40, "rem uses root font");
                        check(p.style.width == 48, "rlh uses root line height");
                        check(p.style.color == 0xff173456, "inherited CSS variable");
                    }
                }
                check(first(contents).children.length == 1, "unit fixture paragraph");
                break;
            case "modes":
                Object[] nodes = body.children;
                Element section = (Element) nodes[0];
                int[] tags = {ViewTree.LINK, ViewTree.IMAGE, ViewTree.BREAK, ViewTree.RULE, ViewTree.LIST_ITEM};
                for (int i = 0; i < tags.length; i++) check(((Element) section.children[i]).tag == tags[i], "tag code");
                int[] modes = {ViewTree.ROW, ViewTree.ROW_REVERSE, ViewTree.BLOCK, ViewTree.COLUMN_REVERSE};
                for (int i = 0; i < modes.length; i++) check(((Element) nodes[i + 1]).kind == modes[i], "flex direction");
                Element grid = (Element) nodes[5];
                for (int mode : new int[]{ViewTree.TABLE, ViewTree.TABLE_GROUP, ViewTree.TABLE_ROW, ViewTree.TABLE_CELL}) {
                    check(grid.kind == mode, "table role");
                    if (mode != ViewTree.TABLE_CELL) grid = first(grid);
                }
                break;
            case "compact":
                Element article = first(body);
                ViewTree.Style st = article.style;
                check(st.font.equals("Mail Sample") && st.weight == 650 && st.color == 0xff214365, "custom font");
                check(st.width == 123 && st.height == 45 && st.lineHeight == 22, "dimensions");
                check(st.marginTop == 1 && st.marginRight == 2 && st.marginBottom == 3 && st.marginLeft == 4, "margins");
                check(st.padTop == 5 && st.padRight == 6 && st.padBottom == 7 && st.padLeft == 8, "padding");
                check(st.border == 2 && st.borderColor == 0xff213456 && st.background == 0xffeefabc, "colors");
                check(st.align() == ViewTree.END && st.space() == ViewTree.PRESERVE && (st.format & 9) == 9, "format");
                Element one = (Element) article.children[0];
                Element two = (Element) article.children[2];
                check(one.style == two.style && one.style.font.equals("fantasy"), "shared sibling override");
                check(java.util.Arrays.equals(tree.images, new String[]{"", "https://z.invalid/a", "cid:a"}), "image order");
                int occurrences = 0;
                for (Object n : body.children) if (n instanceof Element && ((Element)n).tag == ViewTree.IMAGE) {
                    check(((Element)n).image == (occurrences == 1 ? 2 : 1), "dense duplicate image ID");
                    occurrences++;
                }
                check(occurrences == 3, "all images retained");
                break;
            case "wide-tree":
                check(body.children.length == 9994, "wide tree");
                check(((Element) body.children[9993]).style.color == 0xff876543, "last sibling selected");
                check(((Element) body.children[0]).style == ((Element) body.children[9992]).style, "siblings reuse style");
                break;
            case "layers":
                Element card = first(body);
                check(((Element) card.children[0]).style.color == 0xffff0000, "first sibling");
                check(((Element) card.children[1]).style.color == 0xff123456, "nested layer");
                break;
            case "shorthands":
                Element box = first(body);
                check(box.style.width == 41, "namespaced selector after invalid CSS");
                check(box.style.color == 0xff123456, "registered property's initial value");
                check(box.style.background == 0xff234567, "invalid background preserves prior color");
                check(box.style.padLeft == 7 && box.style.padTop == 3, "variable padding survives invalid priority");
                break;
            case "borders":
                check(body.style.border == 0, "no default body outline");
                check(findWithText(body, ViewTree.GENERIC, "default").style.border == 0, "no default paragraph outline");
                check(findWithText(body, ViewTree.GENERIC, "hidden").style.border == 0, "hidden border has no width");
                check(findWithText(body, ViewTree.GENERIC, "visible").style.border == 3, "authored visible border");
                break;
            case "email-css":
                Element message = first(body);
                check(message.style.color == 0xff123456, "unsupported CSS runs fallback");
                check(message.style.width == 32, "accepted width property");
                check(message.style.padLeft == 3 && message.style.padTop == 2, "accepted padding shorthand");
                break;
            default:
                throw new AssertionError("Unknown check " + args[0]);
        }
    }

    private static void nestedArtworkText(Element node, java.util.Map<String, Integer> cells,
            java.util.Map<String, Integer> images) {
        if (node.tag == ViewTree.IMAGE) images.put(node.alt, (int) node.blockImageAlign);
        for (Object child : node.children) {
            if (child instanceof Element) nestedArtworkText((Element) child, cells, images);
            else if (node.kind == ViewTree.TABLE_CELL) cells.put(child.toString(), node.style.align());
        }
    }

    private static void artworkTracks(Element node, java.util.Map<String, Boolean> values) {
        if (node.tag == ViewTree.IMAGE) {
            check(node.blockImageAlign != 0, "all shapes keep individual image placement");
            values.put(node.alt, node.autoArtworkColumn);
        }
        for (Object item : node.children) if (item instanceof Element) artworkTracks((Element) item, values);
    }

    private static Element first(Element parent) {
        for (Object item : parent.children) if (item instanceof Element) return (Element) item;
        throw new AssertionError("Missing child");
    }

    private static Element findWithText(Element parent, int tag, String text) {
        for (Object item : parent.children) {
            if (item instanceof Element) {
                Element child = (Element) item;
                if (tag != child.tag) {
                    continue;
                }
                if (text == null || text.equals(child.alt) ||
                        (child.children.length > 0 && text.equals(child.children[0]))) {
                    return child;
                }
            }
        }
        throw new AssertionError("Missing " + tag + " under " + parent.tag);
    }

    private static void reject(byte[] bytes) {
        try {
            ViewTree.read(bytes);
            throw new AssertionError("Malformed projection accepted");
        } catch (java.io.IOException expected) { }
    }

    private static void check(boolean result, String detail) {
        if (!result) {
            throw new AssertionError(detail);
        }
    }
}
