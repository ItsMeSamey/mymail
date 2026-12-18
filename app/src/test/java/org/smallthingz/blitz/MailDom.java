package org.smallthingz.blitz;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

/** Translates the host HTML parser's inert document to the CSS engine's input. */
public final class MailDom {
    static final int MAX_INPUT = 1024 * 1024;
    private static final int MAX_WIRE = 8 * MAX_INPUT;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(bytes);
    private int nodes;
    private int stylesheets;

    private String paragraphFlow = "";

    static final class Parsed {
        final byte[] wire;
        final String paragraphFlow;

        Parsed(MailDom result) {
            wire = result.bytes.toByteArray();
            paragraphFlow = result.paragraphFlow;
        }
    }

    static byte[] parse(String html) {
        return read(html).wire;
    }

    static Parsed read(String html) {
        if (html.length() > MAX_INPUT || (html.length() > MAX_INPUT / 3
                && html.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT)) {
            throw new UnsupportedDocumentException("HTML exceeds 1 MiB");
        }
        // Parsing a string with an empty base URI performs no I/O.
        Node doc = Parser.htmlParser().parseInput(html, "");
        MailDom result = new MailDom();
        try {
            result.children(doc, 1, true);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return new Parsed(result);
    }

    /** Read the compact table policy from a document already parsed by the app. */
    public static boolean hasUnsupportedTableRows(Iterable<Element> elements) {
        for (Element cell : elements) {
            if (!(cell.normalName().equals("td") || cell.normalName().equals("th")) ||
                    !requiresRowSpan(cell.attr("rowspan"))) continue;
            Element parent = cell;
            while (parent != null && !(parent instanceof org.jsoup.nodes.Document) &&
                    Parser.NamespaceHtml.equals(parent.tag().namespace()) && keepElement(parent.normalName())) {
                parent = parent.parent();
            }
            if (parent instanceof org.jsoup.nodes.Document) {
                return true;
            }
        }
        return false;
    }

    private void children(Node parent, int depth, boolean visible) throws IOException {
        for (int i = 0; i < parent.childNodeSize(); i++) {
            Node node = parent.childNode(i);
            if (++nodes >= 10000 || depth > 64) {
                throw new UnsupportedDocumentException("Message DOM exceeds node or depth limit");
            }
            if (node instanceof Element) {
                Element el = (Element) node;
                boolean keep = visible && Parser.NamespaceHtml.equals(el.tag().namespace())
                        && keepElement(el.normalName());
                if (keep) {
                    if (el.normalName().equals("body")) paragraphFlow = el.attr("data-email-reader-paragraph-flow");
                    if (el.normalName().equals("body") && el.hasAttr("data-email-reader-local-gradient")) {
                        // The compact wire carries solid fills only. The selected rich view paints CSS gradients.
                        throw new UnsupportedDocumentException("Message needs a local CSS gradient");
                    }
                    if (el.normalName().equals("body") && el.hasAttr("data-email-reader-invisible-layout")) {
                        // Preserve the measured boxes without painting or exposing their hidden text.
                        throw new UnsupportedDocumentException("Message needs invisible layout");
                    }
                    if (el.normalName().equals("style")) {
                        String type = el.attr("type");
                        if ((type.isEmpty() || type.equalsIgnoreCase("text/css")) && ++stylesheets > 64) {
                            throw new UnsupportedDocumentException("Too many embedded stylesheets");
                        }
                    }
                    if ((el.normalName().equals("td") || el.normalName().equals("th"))
                            && requiresRowSpan(el.attr("rowspan"))) {
                        throw UnsupportedDocumentException.tableRowSpan();
                    }
                    out.writeByte(1);
                    name(el.normalName());
                    for (Attribute attr : el.attributes()) {
                        String name = attr.getKey();
                        if (keepAttribute(name) && attr.namespace().isEmpty()) {
                            name(name);
                            string(attr.getValue());
                        }
                    }
                    out.writeInt(0); // End of attributes.
                }
                children(el, depth + 1, keep);
                if (keep) out.writeByte(0);
            } else if (visible && (node instanceof TextNode || node instanceof DataNode)) {
                out.writeByte(2);
                string(node instanceof TextNode ? ((TextNode) node).getWholeText()
                        : ((DataNode) node).getWholeData());
            }
        }
    }

    // HTML treats zero as spanning the remaining rows. Absent or invalid values use one row.
    private static boolean requiresRowSpan(String value) {
        if (value.isEmpty()) return false;
        String number = value.trim();
        int at = number.startsWith("+") ? 1 : 0;
        int span = 0;
        int digits = at;
        while (at < number.length()) {
            char c = number.charAt(at);
            if (c < '0' || c > '9') break;
            span = Math.min(2, span * 10 + c - '0');
            at++;
        }
        return at != digits && span != 1;
    }

    private void name(String value) throws IOException {
        int code = token(value);
        if (code == 0) string(value);
        else out.writeByte(code);
    }

    // Keep in wire order with mail_dom.rs. jsoup supplies normalized HTML names.
    static int token(String name) {
        switch (name) {
            case "a": return 128;
            case "b": return 129;
            case "blockquote": return 130;
            case "body": return 131;
            case "br": return 132;
            case "center": return 133;
            case "div": return 134;
            case "em": return 135;
            case "font": return 136;
            case "h1": return 137;
            case "h2": return 138;
            case "h3": return 139;
            case "h4": return 140;
            case "h5": return 141;
            case "h6": return 142;
            case "head": return 143;
            case "hr": return 144;
            case "html": return 145;
            case "i": return 146;
            case "img": return 147;
            case "li": return 148;
            case "ol": return 149;
            case "p": return 150;
            case "pre": return 151;
            case "span": return 152;
            case "strong": return 153;
            case "style": return 154;
            case "table": return 155;
            case "tbody": return 156;
            case "td": return 157;
            case "th": return 158;
            case "thead": return 159;
            case "tr": return 160;
            case "u": return 161;
            case "ul": return 162;
            case "align": return 163;
            case "alt": return 164;
            case "bgcolor": return 165;
            case "border": return 166;
            case "cellpadding": return 167;
            case "cellspacing": return 168;
            case "class": return 169;
            case "color": return 170;
            case "colspan": return 171;
            case "dir": return 172;
            case "face": return 173;
            case "height": return 174;
            case "href": return 175;
            case "hidden": return 176;
            case "id": return 177;
            case "lang": return 178;
            case "name": return 179;
            case "role": return 180;
            case "size": return 181;
            case "src": return 182;
            case "target": return 183;
            case "text": return 184;
            case "title": return 185;
            case "type": return 186;
            case "valign": return 187;
            case "width": return 188;
            default: return 0;
        }
    }

    private void string(String value) throws IOException {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.size() > MAX_WIRE - utf8.length - 16) {
            throw new UnsupportedDocumentException("Expanded message DOM is too large");
        }
        out.writeInt(utf8.length);
        out.write(utf8);
    }

    private static boolean keepElement(String name) {
        switch (name) {
            case "script":
            case "template":
            case "link":
            case "meta":
            case "base":
            case "title":
            case "form":
            case "input":
            case "button":
            case "textarea":
            case "select":
            case "option":
            case "optgroup":
            case "fieldset":
            case "legend":
            case "datalist":
            case "label":
            case "output":
            case "keygen":
            case "iframe":
            case "frame":
            case "frameset":
            case "fencedframe":
            case "portal":
            case "object":
            case "embed":
            case "applet":
            case "canvas":
            case "audio":
            case "video":
            case "source":
            case "track":
                return false;
            default:
                return true;
        }
    }

    private static boolean keepAttribute(String name) {
        if (name.isEmpty() || name.startsWith("on")) return false;
        switch (name) {
            case "action":
            case "formaction":
            case "srcdoc":
            case "srcset":
            case "ping":
            case "autofocus":
            case "contenteditable":
            case "autocomplete":
            case "download":
            case "target":
            case "autoplay":
            case "poster":
                return false;
            default:
                return true;
        }
    }
}
