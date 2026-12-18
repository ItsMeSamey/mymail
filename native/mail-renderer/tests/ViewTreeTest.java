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
            try {
                ViewTree.read(bytes);
                throw new AssertionError("Malformed projection accepted");
            } catch (java.io.IOException expected) {
                return;
            }
        }
        ViewTree tree = ViewTree.read(bytes);
        Element body = tree.body;
        switch (args[0]) {
            case "span-carriers": {
                ViewTree.Spans plan = tree.spans;
                check(tree.version == 3 && plan != null && plan.rows == 2 && plan.columns == 2, "span dimensions");
                Element table = first(body);
                Element firstCell = first(first(first(table)));
                check(plan.cells[0] == firstCell, "span cell carrier identity");
                check("Tuesday 🧪".equals(firstCell.children[0]), "Unicode span label");
                break;
            }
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
            default:
                throw new AssertionError("Unknown check " + args[0]);
        }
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

    private static void check(boolean result, String detail) {
        if (!result) {
            throw new AssertionError(detail);
        }
    }
}
