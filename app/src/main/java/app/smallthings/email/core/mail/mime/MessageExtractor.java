package app.smallthings.email.legacy.mail.internet;


import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.legacy.mail.BodyPart;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Multipart;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.logging.Log;
import org.apache.commons.io.input.BoundedInputStream;
import app.smallthings.email.backend.MailNativeLibrary;
import org.jetbrains.annotations.Nullable;

import static app.smallthings.email.legacy.mail.internet.CharsetSupport.fixupCharset;
import static app.smallthings.email.legacy.mail.internet.MimeUtility.isSameMimeType;
import static app.smallthings.email.legacy.mail.internet.Viewable.Alternative;
import static app.smallthings.email.legacy.mail.internet.Viewable.Html;
import static app.smallthings.email.legacy.mail.internet.Viewable.MessageHeader;
import static app.smallthings.email.legacy.mail.internet.Viewable.Text;

public class MessageExtractor {
    private static final String TAG = "MessageExtractor";

    public static final long NO_TEXT_SIZE_LIMIT = -1L;

    public static String domainProjection() {
        MailNativeLibrary.INSTANCE.load();
        return domainProjectionV1();
    }

    public static long domainAttachmentSize(String size) {
        if (size == null || size.isEmpty()) return 0;
        MailNativeLibrary.INSTANCE.load();
        return domainAttachmentSizeV1(size);
    }

    private static native String domainProjectionV1();
    private static native long domainAttachmentSizeV1(String size);


    private MessageExtractor() {}

    public static String getTextFromPart(Part part) {
        return getTextFromPart(part, NO_TEXT_SIZE_LIMIT);
    }

    public static String getTextFromPart(Part part, long textSizeLimit) {
        if (part == null) {
            throw new IllegalArgumentException("Argument 'part' must not be null");
        }

        try {
            Body body = part.getBody();
            if (body == null) {
                Log.v(TAG, "No body present for this message part");
                return null;
            }

            if (body instanceof TextBody) {
                TextBody textBody = (TextBody) body;
                return textBody.getRawText();
            }

            String mimeType = part.getMimeType();
            if (mimeType != null && MimeUtility.isTextType(mimeType) ||
                    part.isMimeType("application/pgp")) {
                return getTextFromTextPart(part, body, mimeType, textSizeLimit);
            }

            Log.w(TAG, "Provided non-text part: %s", mimeType);
        } catch (IOException | MessagingException e) {
            Log.e(TAG, e, "Unable to getTextFromPart");
        }

        return null;
    }

    private static String getTextFromTextPart(Part part, Body body, String mimeType, long textSizeLimit)
            throws IOException, MessagingException {
        String charset = PartExtensions.getCharset(part);
        InputStream in = MimeUtility.decodeBody(body);
        String text;
        try {
            InputStream source = in;
            if (charset == null && isSameMimeType(mimeType, "text/html")) {
                // Preserve the single, unbounded-by-preview sniff. Replay those
                // exact decoded bytes; don't open and transfer-decode twice.
                byte[] prefix = new byte[256];
                int read = in.read(prefix, 0, prefix.length);
                if (read > 0) {
                    MailNativeLibrary.INSTANCE.load();
                    charset = htmlCharset(prefix, read);
                    PushbackInputStream replay = new PushbackInputStream(in, read);
                    replay.unread(prefix, 0, read);
                    source = replay;
                }
            }
            charset = fixupCharset(charset, getMessageFromPart(part));
            if (textSizeLimit != NO_TEXT_SIZE_LIMIT) source = new BoundedInputStream(source, textSizeLimit);
            text = CharsetSupport.readToString(source, charset);
        } finally {
            try {
                MimeUtility.closeInputStreamWithoutDeletingTemporaryFiles(in);
            } catch (IOException e) { /* Ignore */ }
        }

        return FlowedMessageUtils.deflow(text, part.getContentType());
    }

    public static boolean hasMissingParts(Part part) {
        if (part == null) return true;
        Body body = part.getBody();
        if (!(body instanceof Multipart)) return body == null;
        List<Part> nodes = new ArrayList<>();
        nodes.add(part);
        MailNativeLibrary.INSTANCE.load();
        int[] plan = extractParts(4, code -> describe(nodes, code, null));
        return plan == null || plan.length != 0;
    }

    public static void findViewablesAndAttachments(Part part,
            @Nullable List<Viewable> views, @Nullable List<Part> files) throws MessagingException {
        if (views == null && files == null) throw new IllegalArgumentException("Missing MIME outputs");
        project(part, views, files, null);
    }

    public static Set<Part> getTextParts(Part part) throws MessagingException {
        Set<Part> parts = new HashSet<>();
        project(part, null, null, parts);
        return parts;
    }

    static Part findLeaf(Part root, java.util.function.Predicate<Part> matches) throws MessagingException {
        return first(root, 5, matches);
    }

    public static Part findStoredPart(Part root, java.util.function.Predicate<Part> matches) throws MessagingException {
        return first(root, 6, matches);
    }

    public static Part preferredText(Part root, boolean html) throws MessagingException {
        return first(root, html ? 8 : 7, null);
    }

    private static Part first(Part root, int mode, java.util.function.Predicate<Part> matches) throws MessagingException {
        List<Part> nodes = new ArrayList<>();
        nodes.add(root);
        MailNativeLibrary.INSTANCE.load();
        int[] result = extractParts(mode, code -> describe(nodes, code, matches));
        if (result == null || result.length > 1 ||
                (result.length == 1 && (result[0] < 0 || result[0] >= nodes.size()))) {
            throw new MessagingException("Invalid MIME lookup");
        }
        return result.length == 0 ? null : nodes.get(result[0]);
    }

    // Null means malformed or over-budget. Pending host exceptions propagate unchanged.
    @Nullable private static native int[] extractParts(int mode, java.util.function.IntUnaryOperator inspect);

    // Keep Part identity in the JVM. The native owner determines traversal,
    // alternative branch winners and which dispositions are actually needed.
    private static int describe(List<Part> nodes, int code, java.util.function.Predicate<Part> matches) {
        int mode = code >>> 16;
        int index = code & 0xffff;
        if (index >= nodes.size()) return -1;
        Part part = nodes.get(index);
        if (part == null) return -1;
        if (mode == 5 && matches.test(part)) return 12;
        Body body = part.getBody();
        if (body instanceof Multipart multi) {
            List<BodyPart> children = multi.getBodyParts();
            if (children == null) return -1;
            int start = nodes.size(), count = children.size();
            if (count < 0 || count > 65_536 - start) return -1;
            nodes.addAll(children);
            if (nodes.size() != start + count) return -1;
            int shape = 8;
            if (mode == 0) {
                String mime = part.getMimeType();
                if (isSameMimeType(mime, "multipart/alternative")) shape = 9;
                else if (isSameMimeType(mime, "multipart/signed")) shape = 10;
            }
            if (mode == 5 && body instanceof Part nested) {
                if (nodes.size() >= 65_536) return -1;
                nodes.add(nested);
                ++count;
            }
            return (count << 8) | shape;
        }
        if (mode == 6) {
            String type = part.getMimeType();
            return isSameMimeType(type, "text/plain") ? 1 : isSameMimeType(type, "text/html") ? 2 : 7;
        }
        if (mode == 5) {
            if (!(body instanceof Part nested)) return 7;
            if (nodes.size() >= 65_536) return -1;
            nodes.add(nested);
            return (1 << 8) | 8;
        }
        if (mode == 4) return matches.test(part) ? 12 : 7;
        if (mode == 3) return body == null ? 11 : 7;
        if (mode == 2) return 4;
        if (mode == 0 && body instanceof Message message && !"attachment".equalsIgnoreCase(getContentDisposition(part))) {
            if (nodes.size() >= 65_536) return -1;
            nodes.add(message);
            return (1 << 8) | 3;
        }
        if (isPartTextualBody(part)) {
            String mime = part.getMimeType();
            if (isSameMimeType(mime, "text/plain")) return 1;
            return mode == 0 || isSameMimeType(mime, "text/html") ? 2 : 4;
        }
        if (mode == 0 && (isSameMimeType(part.getMimeType(), "application/pgp-signature") ||
                isSameMimeType(part.getMimeType(), "text/rfc822-headers"))) return 7;
        return 4;
    }

    private static void project(Part part, List<Viewable> views, List<Part> files, Set<Part> selected)
            throws MessagingException {
        int mode = (views != null || selected != null ? 1 : 0) | (files != null ? 2 : 0);
        List<Part> nodes = new ArrayList<>();
        nodes.add(part);
        MailNativeLibrary.INSTANCE.load();
        int[] plan = extractParts(mode, code -> describe(nodes, code, null));
        if (plan == null) throw new MessagingException("Invalid or oversized MIME part tree");
        List<Viewable> plain = views, rich = views;
        Set<Part> knownText = null;
        for (int i = 0; i < plan.length; ++i) {
            int index = plan[i] >>> 4;
            if (index >= nodes.size()) throw new MessagingException("Invalid MIME part index");
            Part node = nodes.get(index);
            switch (plan[i] & 15) {
                case 1 -> {
                    if (knownText != null) knownText.add(node);
                    if (selected != null) selected.add(node);
                    if (plain != null) plain.add(new Text(node));
                }
                case 2 -> {
                    if (selected != null) selected.add(node);
                    if (rich != null) rich.add(new Html(node));
                }
                case 3 -> {
                    if (++i >= plan.length || plan[i] < 0 || plan[i] >= nodes.size() ||
                            !(nodes.get(plan[i]) instanceof Message nested)) {
                        throw new MessagingException("Invalid embedded MIME message");
                    }
                    if (views != null) views.add(new MessageHeader(node, nested));
                }
                case 4 -> {
                    if (knownText == null || !knownText.contains(node)) files.add(node);
                }
                case 5 -> {
                    if (views != null) { plain = new ArrayList<>(); rich = new ArrayList<>(); }
                    if (files != null) knownText = new HashSet<>();
                }
                case 6 -> {
                    if (views != null && (!plain.isEmpty() || !rich.isEmpty())) views.add(new Alternative(plain, rich));
                    plain = rich = views;
                    knownText = null;
                }
                default -> throw new MessagingException("Invalid MIME part action");
            }
        }
    }

    /**
     * Collect the viewable textual parts of a message.
     * @return A set of viewable parts of the message.
     * @throws MessagingException In case of an error.
     */
    public static Set<Part> collectTextParts(Message message) throws MessagingException {
        try {
            return getTextParts(message);
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw cancelled;
        } catch (Exception e) {
            throw new MessagingException("Couldn't extract viewable parts", e);
        }
    }

    private static Message getMessageFromPart(Part part) {
        while (part != null) {
            if (part instanceof Message)
                return (Message)part;

            if (!(part instanceof BodyPart))
                return null;

            Multipart multipart = ((BodyPart)part).getParent();
            if (multipart == null)
                return null;

            part = multipart.getParent();
        }
        return null;
    }

    private static native String htmlCharset(byte[] prefix, int length);

    private static boolean isPartTextualBody(Part part) {
        String disposition = part.getDisposition();
        if (disposition != null && MimeParameterDecoder.excludesTextBody(disposition)) return false;
        return part.isMimeType("text/html") || part.isMimeType("text/plain") || part.isMimeType("application/pgp");
    }

    private static String getContentDisposition(Part part) {
        String disposition = part.getDisposition();
        if (disposition != null) {
            return MimeUtility.getHeaderParameter(disposition, null);
        }
        return null;
    }
}
