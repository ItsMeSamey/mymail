package app.smallthings.email.legacy.mail.store.imap;


import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import app.smallthings.email.legacy.mail.LegacyMailLib;
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream;
import app.smallthings.email.legacy.mail.filter.PeekableInputStream;
import app.smallthings.email.legacy.logging.Log;
import okio.Buffer;

import static app.smallthings.email.legacy.mail.LegacyMailLib.DEBUG_PROTOCOL_IMAP;


class ImapResponseParser {
    private static final String TAG = "ImapResponseParser";
    private enum ListEnd { PAREN, BRACKET }

    private PeekableInputStream inputStream;
    private ImapResponse response;
    private Exception exception;
    private boolean utf8Accept;
    private FolderNameCodec folderNameCodec;

    public ImapResponseParser(PeekableInputStream in, FolderNameCodec folderNameCodec) {
        this.inputStream = in;
        this.utf8Accept = false;
        this.folderNameCodec = folderNameCodec;
    }

    public void setUtf8Accepted(final boolean yes) {
        utf8Accept = yes;
        folderNameCodec.setAcceptUtf8Encoding(yes);
    }

    public ImapResponse readResponse() throws IOException {
        return readResponse(null);
    }

    /**
     * Reads the next response available on the stream and returns an {@code ImapResponse} object that represents it.
     */
    public ImapResponse readResponse(ImapResponseCallback callback) throws IOException {
        try {
            int peek = inputStream.peek();
            if (peek == '+') {
                readContinuationRequest(callback);
            } else if (peek == '*') {
                readUntaggedResponse(callback);
            } else {
                readTaggedResponse(callback);
            }

            if (exception != null) {
                throw new ImapResponseParserException("readResponse(): Exception in callback method", exception);
            }

            return response;
        } finally {
            response = null;
            exception = null;
        }
    }

    private void readContinuationRequest(ImapResponseCallback callback) throws IOException {
        parseCommandContinuationRequest();
        response = ImapResponse.newContinuationRequest(callback);

        skipIfSpace();
        String rest = readStringUntilEndOfLine();
        response.add(rest);
    }

    private void readUntaggedResponse(ImapResponseCallback callback) throws IOException {
        parseUntaggedResponse();
        response = ImapResponse.newUntaggedResponse(callback);

        readTokens(response);
    }

    private void readTaggedResponse(ImapResponseCallback callback) throws IOException {
        String tag = parseTaggedResponse();
        response = ImapResponse.newTaggedResponse(callback, tag);

        readTokens(response);
    }

    List<ImapResponse> readStatusResponse(String tag, String commandToLog, String logId,
            UntaggedHandler untaggedHandler) throws IOException, NegativeImapResponseException {

        List<ImapResponse> responses = new ArrayList<>();

        ImapResponse response;
        do {
            response = readResponse();

            if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_IMAP) {
                Log.v(TAG, "%s<<< %s", logId, diagnosticStatus(response));
            }

            if (response.getTag() != null && !response.getTag().equalsIgnoreCase(tag)) {
                Log.w(TAG, "Unexpected tagged response while waiting for command %s on %s", tag, logId);

                Iterator<ImapResponse> responseIterator = responses.iterator();

                while (responseIterator.hasNext()) {
                    ImapResponse delResponse = responseIterator.next();
                    if (delResponse.getTag() != null || delResponse.size() < 2 || (
                            !equalsIgnoreCase(delResponse.get(1), Responses.EXISTS) &&
                            !equalsIgnoreCase(delResponse.get(1), Responses.EXPUNGE))) {
                        responseIterator.remove();
                    }
                }
                response = null;
                continue;
            }

            if (response.getTag() == null && untaggedHandler != null) {
                untaggedHandler.handleAsyncUntaggedResponse(response);
            }

            responses.add(response);
        } while (response == null || response.getTag() == null);

        if (response.size() < 1 || !equalsIgnoreCase(response.get(0), Responses.OK)) {
            String message = "IMAP command " + diagnosticCommand(commandToLog) + " failed: " + diagnosticStatus(response);
            throw new NegativeImapResponseException(message, responses);
        }

        return responses;
    }

    static String diagnosticStatus(ImapResponse response) {
        if (response.isContinuationRequested()) return "continuation";
        if (response.isEmpty()) return "empty response";
        Object first = response.get(0);
        if (equalsIgnoreCase(first, Responses.OK)) return "OK";
        if (equalsIgnoreCase(first, Responses.NO)) return "NO";
        if (equalsIgnoreCase(first, Responses.BAD)) return "BAD";
        if (equalsIgnoreCase(first, Responses.BYE)) return "BYE";
        if (equalsIgnoreCase(first, Responses.PREAUTH)) return "PREAUTH";
        return "data";
    }

    static String diagnosticCommand(String command) {
        if (command == null) return "[command]";
        int separator = command.indexOf(' ');
        String verb = separator < 0 ? command : command.substring(0, separator);
        return switch (verb) {
            case "CAPABILITY", "NOOP", "LOGOUT", "STARTTLS", "AUTHENTICATE", "LOGIN", "SELECT", "EXAMINE",
                    "LIST", "LSUB", "STATUS", "APPEND", "SEARCH", "FETCH", "STORE", "COPY", "MOVE", "UID",
                    "IDLE", "DONE", "CLOSE", "EXPUNGE", "CREATE", "DELETE", "RENAME", "SUBSCRIBE",
                    "UNSUBSCRIBE", "NAMESPACE", "ENABLE", "COMPRESS", "ID" -> verb;
            default -> "[command]";
        };
    }

    private void readTokens(ImapResponse response) throws IOException {
        response.clear();

        Object firstToken = readToken(response);

        checkTokenIsString(firstToken);
        String symbol = (String) firstToken;

        response.add(symbol);

        if (isStatusResponse(symbol)) {
            parseResponseText(response);
        } else if (equalsIgnoreCase(symbol, Responses.LIST) || equalsIgnoreCase(symbol, Responses.LSUB)) {
            parseListResponse(response);
        } else {
            Object token;
            while ((token = readToken(response)) != null) {
                if (!(token instanceof ImapList)) {
                    response.add(token);
                }
            }
        }
    }

    /**
     * Parse {@code resp-text} tokens
     * <p>
     * Responses "OK", "PREAUTH", "BYE", "NO", "BAD", and continuation request responses can
     * contain {@code resp-text} tokens. We parse the {@code resp-text-code} part as tokens and
     * read the rest as sequence of characters to avoid the parser interpreting things like
     * "{123}" as start of a literal.
     * </p>
     * <p>Example:</p>
     * <p>
     * {@code * OK [UIDVALIDITY 3857529045] UIDs valid}
     * </p>
     * <p>
     * See RFC 3501, Section 9 Formal Syntax (resp-text)
     * </p>
     *
     * @param parent
     *         The {@link ImapResponse} instance that holds the parsed tokens of the response.
     *
     * @throws IOException
     *         If there's a network error.
     *
     * @see #isStatusResponse(String)
     */
    private void parseResponseText(ImapResponse parent) throws IOException {
        skipIfSpace();

        int next = inputStream.peek();
        if (next == '[') {
            parseList(parent, '[', ']');
            skipIfSpace();
        }

        String rest = readStringUntilEndOfLine();

        if (rest != null && !rest.isEmpty()) {
            // The rest is free-form text.
            parent.add(rest);
        }
    }

    private void parseListResponse(ImapResponse response) throws IOException {
        expect(' ');
        parseList(response, '(', ')');
        expect(' ');
        String delimiter = parseQuotedOrNil();
        response.add(delimiter);
        expect(' ');
        String name = parseString();
        if (utf8Accept) {
            // RFCs 9051 and 9755 allow UTF8 in folder names. "The
            // "UTF8=ACCEPT" capability indicates that the server
            // ... can provide UTF-8 responses to the "LIST" and
            // "LSUB" commands."
        } else {
            name = folderNameCodec.decode(name);
        }
        response.add(name);
        expect('\r');
        expect('\n');
    }

    private void skipIfSpace() throws IOException {
        if (inputStream.peek() == ' ') {
            expect(' ');
        }
    }

    /**
     * Reads the next token of the response. The token can be one of: String -
     * for NIL, QUOTED, NUMBER, ATOM. Object - for LITERAL.
     * ImapList - for PARENTHESIZED LIST. Can contain any of the above
     * elements including List.
     *
     * @return The next token in the response or null if there are no more
     * tokens.
     */
    private Object readToken(ImapResponse response) throws IOException {
        while (true) {
            Object token = parseToken(response);
            if (!(token instanceof ListEnd)) return token;
            if (isFetchResponse()) throw new IOException("Unexpected FETCH list terminator");
        }
    }

    private Object parseToken(ImapList parent) throws IOException {
        while (true) {
            int ch = inputStream.peek();

            if (ch == '(') {
                return parseList(parent, '(', ')');
            } else if (ch == '[') {
                return parseList(parent, '[', ']');
            } else if (ch == ')') {
                expect(')');
                return ListEnd.PAREN;
            } else if (ch == ']') {
                expect(']');
                return ListEnd.BRACKET;
            } else if (ch == '"' || ch == '{') {
                Object value = ch == '"' ? parseQuoted() : parseLiteral();
                FetchBodyCallback callback = fetchBodyCallback(parent);
                return callback != null && value instanceof String
                        ? callback.decodeBodyString(parent, (String) value) : value;
            } else if (ch == ' ') {
                expect(' ');
            } else if (ch == '\r') {
                expect('\r');
                expect('\n');
                return null;
            } else if (ch == '\n') {
                expect('\n');
                return null;
            } else if (ch == '\t') {
                expect('\t');
            } else {
                String atom = parseBareString(true);
                FetchBodyCallback callback = fetchBodyCallback(parent);
                return callback != null ? callback.decodeBodyAtom(parent, atom) : atom;
            }
        }
    }

    private String parseString() throws IOException {
        int ch = inputStream.peek();

        if (ch == '"') {
            return parseQuoted();
        } else if (ch == '{') {
            return (String) parseLiteral();
        } else {
            return parseBareString(false);
        }
    }

    private boolean parseCommandContinuationRequest() throws IOException {
        expect('+');
        return true;
    }

    private void parseUntaggedResponse() throws IOException {
        expect('*');
        expect(' ');
    }

    private String parseTaggedResponse() throws IOException {
        return readStringUntil(' ');
    }

    private ImapList parseList(ImapList parent, char start, char end) throws IOException {
        expect(start);

        ImapList list = new ImapList();
        parent.add(list);

        ListEnd expected = end == ')' ? ListEnd.PAREN : ListEnd.BRACKET;

        Object token;
        while (true) {
            token = parseToken(list);
            if (token == null) {
                if (isFetchResponse()) throw new IOException("Unterminated FETCH list");
                return null;
            } else if (token == expected) {
                break;
            } else if (token instanceof ListEnd) {
                throw new IOException("Mismatched IMAP list terminator");
            } else if (!(token instanceof ImapList)) {
                list.add(token);
            }
        }

        return list;
    }

    private FetchBodyCallback fetchBodyCallback(ImapList parent) {
        if (response.getCallback() instanceof FetchBodyCallback && response.getKeyedValue("FETCH") == parent) {
            return (FetchBodyCallback) response.getCallback();
        }
        return null;
    }

    private boolean isFetchResponse() {
        return response.getTag() == null && response.size() >= 2 && equalsIgnoreCase(response.get(1), "FETCH");
    }

    private String parseBareString(boolean allowBrackets) throws IOException {
        StringBuilder sb = new StringBuilder();

        int ch;
        while (true) {
            ch = inputStream.peek();
            if (ch == -1) {
                throw new IOException("parseBareString(): end of stream reached");
            }

            if (ch == '(' || ch == ')' || (allowBrackets && (ch == '[' || ch == ']')) ||
                    ch == '{' || ch == ' ' || ch == '"' ||
                    (ch >= 0x00 && ch <= 0x1f) || ch == 0x7f) {

                if (sb.length() == 0) {
                    throw new IOException(String.format("parseBareString(): (%04x %c)", ch, ch));
                }

                return sb.toString();
            } else {
                sb.append((char) inputStream.read());
            }
        }
    }

    /**
     * A "{" has been read. Read the rest of the size string, the space and then notify the callback with an
     * {@code InputStream}.
     */
    private Object parseLiteral() throws IOException {
        expect('{');

        int size;
        try {
            size = Integer.parseInt(readStringUntil('}'));
        } catch (NumberFormatException e) {
            throw new ImapResponseParserException("Invalid value for size of literal string");
        }

        if (size < 0) {
            throw new ImapResponseParserException("Invalid value for size of literal string");
        }

        expect('\r');
        expect('\n');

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

        byte[] data = new byte[size];
        int read = 0;
        while (read != size) {
            int count = inputStream.read(data, read, size - read);
            if (count == -1) {
                throw new IOException("parseLiteral(): end of stream reached");
            }
            read += count;
        }

        return new String(data, "UTF8");
    }

    private String parseQuoted() throws IOException {
        expect('"');

        Buffer buffer = new Buffer();
        int ch;
        boolean escape = false;
        while ((ch = inputStream.read()) != -1) {
            if (!escape && ch == '\\') {
                // Found the escape character
                escape = true;
            } else if (!escape && ch == '"') {
                return buffer.readUtf8();
            } else {
                buffer.writeByte(ch);
                escape = false;
            }
        }

        throw new IOException("parseQuoted(): end of stream reached");
    }

    private String parseQuotedOrNil() throws IOException {
        int peek = inputStream.peek();
        if (peek == '"') {
            return parseQuoted();
        } else {
            parseNil();
            return null;
        }
    }

    private void parseNil() throws IOException {
        expect('N');
        expect('I');
        expect('L');
    }

    private String readStringUntil(char end) throws IOException {
        StringBuilder sb = new StringBuilder();

        int ch;
        while ((ch = inputStream.read()) != -1) {
            if (ch == end) {
                return sb.toString();
            } else {
                sb.append((char) ch);
            }
        }

        throw new IOException("readStringUntil(): end of stream reached while waiting for " + formatChar(end));
    }

    private String formatChar(char value) {
        return value < 32 ? "[" + Integer.toString(value) + "]" : "'" + value + "'";
    }

    private String readStringUntilEndOfLine() throws IOException {
        String rest = readStringUntil('\r');
        expect('\n');

        return rest;
    }

    private void expect(char expected) throws IOException {
        int readByte = inputStream.read();
        if (readByte != expected) {
            throw new IOException(String.format("Expected %04x (%c) but got %04x (%c)",
                    (int) expected, expected, readByte, (char) readByte));
        }
    }

    private boolean isStatusResponse(String symbol) {
        return symbol.equalsIgnoreCase(Responses.OK) ||
                symbol.equalsIgnoreCase(Responses.NO) ||
                symbol.equalsIgnoreCase(Responses.BAD) ||
                symbol.equalsIgnoreCase(Responses.PREAUTH) ||
                symbol.equalsIgnoreCase(Responses.BYE);
    }

    public static boolean equalsIgnoreCase(Object token, String symbol) {
        return token instanceof String && symbol.equalsIgnoreCase((String) token);

    }

    private void checkTokenIsString(Object token) {
        if (!(token instanceof String)) {
            throw new ImapResponseParserException("Unexpected non-string token");
        }
    }
}
