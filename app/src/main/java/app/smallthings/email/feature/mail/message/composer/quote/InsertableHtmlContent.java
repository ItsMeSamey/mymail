package app.smallthings.email.legacy.message.quote;

import java.io.Serializable;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamField;

/** The original quote and its raw UTF-16 anchors. Rust owns all insertion. */
public final class InsertableHtmlContent implements Serializable {
    private static final long serialVersionUID = 2397327034L;

    // Stay wire-compatible with saved Activities without keeping a second
    // mutable copy of the whole document between saves.
    private enum InsertionLocation { BEFORE_QUOTE, AFTER_QUOTE }
    private static final ObjectStreamField[] serialPersistentFields = {
            new ObjectStreamField("headerInsertionPoint", int.class),
            new ObjectStreamField("footerInsertionPoint", int.class),
            new ObjectStreamField("quotedContent", StringBuilder.class),
            new ObjectStreamField("userContent", StringBuilder.class),
            new ObjectStreamField("insertionLocation", InsertionLocation.class),
    };

    private transient String source;
    private transient int header;
    private transient int footer;

    public InsertableHtmlContent() { this("", 0, 0); }

    public InsertableHtmlContent(String source, int header, int footer) {
        bind(source, header, footer);
    }

    private void bind(String value, int top, int bottom) {
        source = value;
        header = top < 0 || top > value.length() ? 0 : top;
        footer = bottom < 0 || bottom > value.length() ? value.length() : bottom;
    }

    public String getQuotedContent() { return source; }
    public int getHeaderInsertionPoint() { return header; }
    public int getFooterInsertionPoint() { return footer; }

    private void writeObject(ObjectOutputStream out) throws IOException {
        ObjectOutputStream.PutField fields = out.putFields();
        fields.put("headerInsertionPoint", header);
        fields.put("footerInsertionPoint", footer);
        fields.put("quotedContent", new StringBuilder(source));
        fields.put("userContent", new StringBuilder());
        fields.put("insertionLocation", InsertionLocation.BEFORE_QUOTE);
        out.writeFields();
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        ObjectInputStream.GetField fields = in.readFields();
        if (!(fields.get("quotedContent", null) instanceof StringBuilder value)) {
            throw new InvalidObjectException("Missing quote");
        }
        bind(value.toString(), fields.get("headerInsertionPoint", 0), fields.get("footerInsertionPoint", 0));
    }
}
