package org.smallthingz.blitz;

import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.LocaleList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.smallthingz.blitz.ViewTree.Element;
import org.smallthingz.blitz.ViewTree.Style;

/** Research-only shape classes. Compare with stock Android line breaks and bounds before using. */
final class TableWitnessClasses {
    private final Paint paint;
    private final float density, fontScale;
    private final LocaleList locales;
    private int inspectedCharacters;
    private final Map<String,String> shapes = new HashMap<>();

    TableWitnessClasses(Paint snapshot, float density, float fontScale) {
        paint = new Paint(snapshot);
        locales = snapshot.getTextLocales();
        this.density = density;
        this.fontScale = fontScale;
    }

    int[] classify(List<Element> rows) {
        int[] ids = new int[rows.size()];
        Map<String,Integer> classes = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            if (Thread.currentThread().isInterrupted()) return null;
            StringBuilder key = new StringBuilder();
            key.append(i == 0 ? 'A' : i == rows.size()-1 ? 'Z' : 'M');
            Element row = rows.get(i);
            elementKey(key, row);
            for (Object child : row.children) {
                if (!(child instanceof Element)) return null;
                Element cell = (Element) child;
                if (!walk(key, cell, cell.lang, new int[1])) return null;
            }
            String signature = key.toString();
            Integer id = classes.get(signature);
            if (id == null) {
                id = classes.size();
                if (id >= 32 || (id + 1) * 4 > rows.size()) return null;
                classes.put(signature, id);
            }
            ids[i] = id;
        }
        return ids;
    }

    private boolean walk(StringBuilder key, Element node, String lang, int[] runs) {
        // A standalone painted link is a separate native widget with its own intrinsic size.
        if (node.tag == ViewTree.IMAGE || node.image != 0 || !Float.isNaN(node.inlineLinkRadius)) return false;
        elementKey(key, node);
        if (node.tag == ViewTree.BREAK) runs[0] = 0;
        for (Object child : node.children) {
            if (child instanceof String) {
                String text = (String) child;
                // One independently styled run per hard line. Reject mixed run shaping.
                if (++runs[0] > 1 || text.isEmpty() || text.length() > 256 ||
                        text.startsWith(" ") || text.endsWith(" ") || text.contains("  ")) return false;
                inspectedCharacters += text.length();
                if (inspectedCharacters > 48 * 1024) return false;
                boolean digits = false, ascii = true;
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c < 32) return false;
                    ascii &= c <= 126;
                    digits |= '0' <= c && c <= '9';
                }
                boolean shape = digits && ascii;
                key.append(shape ? 'S' : 'T');
                item(key, shape ? shaped(text, node.style, lang) : text);
            } else if (!(child instanceof Element) || !((Element) child).inline() ||
                    !walk(key, (Element) child, lang, runs)) return false;
        }
        key.append(')');
        return true;
    }

    private static void elementKey(StringBuilder key, Element node) {
        Style s = node.style;
        key.append('(').append(node.kind).append(',').append(node.tag).append(',').append(node.colspan)
                .append(',').append(s.format).append(',').append(!node.href.isEmpty()).append(',');
        item(key, node.lang);
        item(key, s.font);
        for (float f : new float[] {s.size,s.weight,s.lineHeight,s.marginLeft,s.marginRight,s.marginTop,
                s.marginBottom,s.padLeft,s.padRight,s.padTop,s.padBottom,s.width,s.height,s.border}) {
            key.append(Float.floatToIntBits(f)).append(',');
        }
    }

    private String shaped(String text, Style style, String lang) {
        int size = Math.max(1, Math.min(1024, (int)Math.round((double)style.size * fontScale * density)));
        int weight = (int) style.weight;
        boolean italic = (style.format & 1) != 0;
        boolean rtl = (style.format & 8) != 0;
        StringBuilder name = new StringBuilder();
        item(name, style.font);
        item(name, lang);
        name.append(size).append(',').append(weight).append(',').append(italic).append(',').append(rtl);
        item(name, text);
        String lookup = name.toString();
        String cached = shapes.get(lookup);
        if (cached != null) return cached;
        Typeface base = Typeface.create(style.font, Typeface.NORMAL);
        paint.setTypeface(Typeface.create(base, Math.max(1, Math.min(1000, weight)), italic));
        paint.setTextSize(size);
        if (!lang.isEmpty()) paint.setTextLocale(Locale.forLanguageTag(lang));
        else paint.setTextLocales(locales);
        char[] chars = text.toCharArray();
        float[] advances = new float[chars.length];
        paint.getTextWidths(chars, 0, chars.length, advances);
        Rect bounds = new Rect();
        paint.getTextBounds(chars, 0, chars.length, bounds);
        StringBuilder result = new StringBuilder();
        result.append(Float.floatToIntBits(paint.getRunAdvance(chars, 0, chars.length, 0, chars.length,
                rtl, chars.length))).append('/');
        result.append(bounds.left).append(',').append(bounds.top).append(',')
                .append(bounds.right).append(',').append(bounds.bottom).append('/');
        for (int i = 0; i < chars.length; i++) {
            char ch = chars[i];
            result.append(ch >= '0' && ch <= '9' ? '0' : ch).append(':')
                    .append(Float.floatToIntBits(advances[i])).append(',');
        }
        String signature = result.toString();
        shapes.put(lookup, signature);
        return signature;
    }

    private static void item(StringBuilder key, String value) {
        key.append(value.length()).append(':').append(value);
    }
}
