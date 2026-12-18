package app.smallthings.email.legacy.mail.store.imap;


import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import app.smallthings.email.backend.MailBackend;
import app.smallthings.email.legacy.mail.LegacyMailLib;
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream;
import app.smallthings.email.legacy.mail.filter.PeekableInputStream;
import app.smallthings.email.legacy.logging.Log;
import okio.Buffer;

import static app.smallthings.email.legacy.mail.LegacyMailLib.DEBUG_PROTOCOL_IMAP;


class ImapResponseParser {
    private static final String TAG = "ImapResponseParser";
    // Header, 32 receipts and the first 64 bracket bits. Rust can request
    // more bits for a deeper list without recursive Java calls.
    private long[] tape = new long[37];
    private java.util.ArrayDeque<ImapList> parents = new java.util.ArrayDeque<>();
    private Buffer partial;
    private final PeekableInputStream inputStream;
    private ImapResponse response;
    private Exception exception;
    private boolean utf8Accept;

    public ImapResponseParser(PeekableInputStream in) {
        this.inputStream = in;
        this.utf8Accept = false;
    }

    public void setUtf8Accepted(final boolean yes) {
        utf8Accept = yes;
    }

    public ImapResponse readResponse() throws IOException {
        return readResponse(null);
    }

    public ImapResponse readResponse(ImapResponseCallback callback) throws IOException {
        tape[0] = tape[1] = tape[2] = 0;
        try {
            readFrame(callback);
            if (exception != null) {
                throw new ImapResponseParserException("readResponse(): Exception in callback method", exception);
            }
            return response;
        } finally {
            if (tape.length == 37) {
                parents.clear();
            } else {
                // Do not retain a deeply nested response's backing arrays.
                tape = new long[37];
                parents = new java.util.ArrayDeque<>();
            }
            partial = null;
            response = null;
            exception = null;
        }
    }

    private void readFrame(ImapResponseCallback callback) throws IOException {
        String word = null;
        SearchResponse search = null;
        ImapList parent = null;
        while (true) {
            int available = inputStream.buffered();
            if (available == 0) throw new IOException("End of IMAP syntax");
            int base = inputStream.getPosition();
            int count = MailBackend.INSTANCE.readImap(inputStream.getWindow(), base, available, word, tape);
            if (count < 0) throw new IOException("Invalid IMAP decoder state");
            word = null;
            int consumed = 0;
            for (int i = 4; i < 4 + count; i++) {
                long event = tape[i];
                int flags = (int) (event >>> 56), arg = (int) event;
                int end = (int) (event >>> 32) & 0xffff;
                inputStream.consume(end - consumed);
                consumed = end;
                int op = flags & 31;
                switch (op) {
                    case 1 -> parent = response = ImapResponse.newUntaggedResponse(callback);
                    case 2 -> parent = response = ImapResponse.newTaggedResponse(callback, text(base, arg, false));
                    case 3 -> parent = response = ImapResponse.newContinuationRequest(callback);
                    case 4 -> {
                        if (partial == null) partial = new Buffer();
                        partial.write(inputStream.getWindow(), base + (arg >>> 16), arg & 0xffff);
                    }
                    case 5, 6, 7 -> {
                        Object value = op == 7 ? literal(arg) : text(base, arg, op == 6);
                        if ((flags & 128) != 0) {
                            if (value instanceof String name) word = name;
                            else if (parent.isEmpty()) throw syntaxError(1);
                        }
                        if ((flags & 32) != 0) {
                            parent.add(FolderNameCodec.decode((String) value, utf8Accept));
                        } else if ((flags & 64) != 0) {
                            search.appendAtom(value instanceof String id ? id : null);
                        } else {
                            if (response.getCallback() instanceof FetchBodyCallback body && value instanceof String token &&
                                    response.getKeyedValue("FETCH") == parent) {
                                value = op == 5 ? body.decodeBodyAtom(parent, token) : body.decodeBodyString(parent, token);
                            }
                            parent.add(value);
                        }
                    }
                    case 8 -> {
                        parents.push(parent);
                        ImapList child = new ImapList();
                        parent.add(child);
                        parent = child;
                    }
                    case 9 -> {
                        parent = parents.pop();
                        if (arg != 0) {
                            parent.remove(1);
                            search.appendAtom(null);
                        }
                    }
                    case 10 -> parent.add(null);
                    case 11 -> {
                        String rest = text(base, arg, false);
                        if (response.isContinuationRequested() || !rest.isEmpty()) response.add(rest);
                    }
                    case 12 -> search = new SearchResponse();
                    case 13 -> {
                        search.appendBatch(tape, i);
                        i += arg;
                    }
                    case 14 -> search.appendAtom(null);
                    case 15 -> {
                        if (arg != 0) {
                            response.remove(1);
                            search.appendAtom(null);
                        }
                        if (search != null) response.add(search);
                        return;
                    }
                    case 16 -> throw syntaxError(arg);
                    case 17 -> tape = java.util.Arrays.copyOf(tape, Math.multiplyExact(tape.length, 2));
                    default -> throw new IOException("Invalid IMAP action");
                }
            }
            // The last receipt may have streamed a literal past this window.
            inputStream.consume((int) tape[3] - consumed);
        }
    }

    private String text(int base, int span, boolean utf8) {
        Charset charset = utf8 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1;
        int start = base + (span >>> 16), length = span & 0xffff;
        byte[] bytes = inputStream.getWindow();
        if (partial == null) return new String(bytes, start, length, charset);
        String result = partial.write(bytes, start, length).readString(charset);
        partial = null;
        return result;
    }

    private static IOException syntaxError(int code) {
        return switch (code) {
            case 1 -> throw new ImapResponseParserException("Unexpected non-string token");
            case 2 -> throw new ImapResponseParserException("Invalid value for size of literal string");
            case 3 -> new IOException("Mismatched IMAP list terminator");
            case 4 -> new IOException("Unterminated FETCH list");
            case 5 -> new IOException("Unexpected FETCH list terminator");
            case 6 -> new IOException("Empty IMAP atom");
            case 7 -> new IOException("Unterminated IMAP control list");
            default -> wrongByte((char) ((code >>> 8) & 255), code & 255);
        };
    }

    List<ImapResponse> readStatusResponse(String tag, String commandToLog, String logId,
            UntaggedHandler untaggedHandler) throws IOException, NegativeImapResponseException {

        List<ImapResponse> responses = new ArrayList<>();

        while (true) {
            ImapResponse response = readResponse();
            if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_IMAP) {
                Log.v(TAG, "%s<<< %s", logId, diagnosticStatus(response));
            }

            String seen = response.getTag();
            int tagKind = seen == null ? 0 : seen.equalsIgnoreCase(tag) ? 1 : 2;
            boolean ok = tagKind == 1 && !response.isEmpty() && equalsIgnoreCase(response.get(0), Responses.OK);
            switch (MailBackend.INSTANCE.statusReceipt(tagKind, untaggedHandler != null, ok)) {
                case 0 -> responses.add(response);
                case 1 -> {
                    untaggedHandler.handleAsyncUntaggedResponse(response);
                    responses.add(response);
                }
                case 2 -> {
                    Log.w(TAG, "Unexpected tagged response while waiting for command %s on %s", tag, logId);
                    responses.removeIf(row -> !MailBackend.INSTANCE.keepAfterForeignTag(row.isTagged(),
                            row.size() >= 2 && (equalsIgnoreCase(row.get(1), Responses.EXISTS) ||
                                    equalsIgnoreCase(row.get(1), Responses.EXPUNGE))));
                }
                case 3 -> {
                    responses.add(response);
                    return responses;
                }
                case 4 -> {
                    responses.add(response);
                    String message = "IMAP command " + diagnosticCommand(commandToLog) + " failed: " + diagnosticStatus(response);
                    throw new NegativeImapResponseException(message, responses);
                }
                default -> throw new IOException("Invalid IMAP completion action");
            }
        }
    }

    static String diagnosticStatus(ImapResponse response) {
        if (response.isContinuationRequested()) return "continuation";
        if (response.isEmpty()) return "empty response";
        return MailBackend.INSTANCE.diagnosticStatus(response.get(0));
    }

    static String diagnosticCommand(String command) {
        return MailBackend.INSTANCE.diagnosticCommand(command);
    }

    private Object literal(int size) throws IOException {
        if (size == 0) {
            return "";
        }

        if (response.getCallback() != null) {
            FixedLengthInputStream fixed = new FixedLengthInputStream(inputStream, size);

            Exception callbackException = null;
            Object result = null;
            try {
                result = response.getCallback().foundLiteral(response, fixed);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                callbackException = e;
            }

            boolean someDataWasRead = fixed.available() != size;
            if (someDataWasRead && result == null && callbackException == null) {
                throw new AssertionError("Callback consumed some data but returned no result");
            }
            if (result != null || callbackException != null) {
                fixed.skipRemaining();
            }

            if (callbackException != null) {
                if (exception == null) {
                    exception = callbackException;
                }
                return "EXCEPTION";
            }

            if (result != null) {
                return result;
            }
        }

        // Never allocate an entire advertised literal before receiving its bytes.
        // The normal FETCH path streams through the callback above.
        if (size > 8192) {
            FixedLengthInputStream fixed = new FixedLengthInputStream(inputStream, size);
            InputStreamReader reader = new InputStreamReader(fixed, StandardCharsets.UTF_8);
            StringBuilder result = new StringBuilder(4096);
            char[] chunk = new char[2048];
            int n;
            while ((n = reader.read(chunk)) != -1) result.append(chunk, 0, n);
            if (fixed.available() != 0) throw new IOException("Incomplete literal");
            return result.toString();
        }

        byte[] data = new byte[size];
        int read = 0;
        while (read != size) {
            int count = inputStream.read(data, read, size - read);
            if (count <= 0) {
                throw new IOException("parseLiteral(): end of stream reached");
            }
            read += count;
        }

        return new String(data, StandardCharsets.UTF_8);
    }

    private static IOException wrongByte(char expected, int observed) {
        return new IOException(String.format("Expected %04x (%c) but got %04x (%c)",
                (int) expected, expected, observed, (char) observed));
    }

    public static boolean equalsIgnoreCase(Object token, String symbol) {
        return token instanceof String && symbol.equalsIgnoreCase((String) token);
    }
}
