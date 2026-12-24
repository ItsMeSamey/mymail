package app.smallthings.email.legacy.mail.store.pop3;


import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import app.smallthings.email.legacy.mail.FetchProfile;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.legacy.mail.LegacyMailLib;
import app.smallthings.email.legacy.mail.MessageRetrievalListener;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.logging.Log;
import org.jetbrains.annotations.NotNull;

import static app.smallthings.email.legacy.mail.LegacyMailLib.DEBUG_PROTOCOL_POP3;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.*;


/**
 * POP3 only supports one folder, "Inbox". So the folder name is the ID here.
 */
public class Pop3Folder {
    private static final String TAG = "Pop3Folder";

    public static final String INBOX = "INBOX";

    static { app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load(); }
    private static final int UID_ROWS = 0, SIZE_ROWS = 1, DELETE_ROWS = 2, STAT = 3, UID = 4, SIZE = 5;
    private static native int rowsV1(String packet, int mode, int[] rows);
    private static native int byteRowsV2(byte[] packet, int size, int mode, int first, int last, int[] rows);
    private static native int[] downloadPlanV1();
    private static native String numberedCommandV1(int operation, int number, int lines);
    private static final int REQUEST_UIDL = 1, REQUEST_LIST = 2, REQUEST_RETR = 3, REQUEST_TOP = 4, REQUEST_DELE = 5;

    private static String numbered(int operation, Integer number, int lines) throws IOException {
        if (number == null) throw new IOException("Missing POP3 message number");
        String command = numberedCommandV1(operation, number, lines);
        if (command == null) throw new IOException("Invalid POP3 command arguments");
        return command;
    }

    private static final class Download {
        // Lazily initialize only the read-only folder path. Settings checks,
        // connection authentication and deletion do not consume this table.
        private static final int[] PLAN = downloadPlanV1();

        static boolean sparse(int missing, int count) {
            return missing < PLAN[0] && count > PLAN[1];
        }

        static int body(FetchProfile profile) {
            int facts = profile.contains(FetchProfile.Item.BODY) ? 1 :
                    profile.contains(FetchProfile.Item.BODY_SANE) ? 2 :
                    profile.contains(FetchProfile.Item.STRUCTURE) ? 4 : 0;
            return PLAN[3 + facts];
        }

        static int envelope(FetchProfile profile, boolean listener) {
            int facts = profile.contains(FetchProfile.Item.ENVELOPE) ? (profile.size() == 1 ? 3 : 1) : 0;
            return PLAN[11 + facts + (listener ? 4 : 0)];
        }

        static boolean top(Pop3Connection connection) {
            boolean notAdvertised = connection.isTopNotAdvertised();
            return PLAN[19 + (notAdvertised ? (connection.supportsTop() ? 3 : 1) : 0)] != 0;
        }

        static boolean topFailure(Pop3Connection connection) {
            return PLAN[23 + (connection.supportsTop() ? 1 : 0)] != 0;
        }

        static int receipt(boolean complete) { return PLAN[25 + (complete ? 1 : 0)]; }
        static int lines(int budget) { return budget > 0 ? budget / PLAN[2] : -1; }
    }

    private Pop3Store pop3Store;
    private Map<String, Pop3Message> uidToMsgMap = new HashMap<>();
    private Map<Integer, Pop3Message> msgNumToMsgMap = new HashMap<>();
    private Map<String, Integer> uidToMsgNumMap = new HashMap<>();
    private String name;
    private int messageCount;
    private Pop3Connection connection;

    Pop3Folder(Pop3Store pop3Store, String name) {
        super();
        this.pop3Store = pop3Store;
        this.name = name;
    }

    public synchronized void open() throws MessagingException {
        if (isOpen()) {
            return;
        }

        if (!INBOX.equals(name)) {
            throw new MessagingException("Folder does not exist");
        }

        connection = pop3Store.createConnection();
        try {
            connection.open();

            messageCount = single(connection.executeSimpleCommand(STAT_COMMAND), STAT)[0];

            uidToMsgMap.clear();
            msgNumToMsgMap.clear();
            uidToMsgNumMap.clear();
        } catch (IOException e) {
            handleIOException(e);
        }
    }

    public boolean isOpen() {
        return connection != null && connection.isOpen();
    }

    public void close() {
        try {
            if (isOpen()) {
                connection.executeSimpleCommand(QUIT_COMMAND);
            }
        } catch (Exception e) {
            /*
             * QUIT may fail if the connection is already closed. We don't care. It's just
             * being friendly.
             */
        }

        if (connection != null) {
            connection.close();
            connection = null;
        }
    }

    public String getServerId() {
        return name;
    }

    public String getName() {
        return name;
    }

    public int getMessageCount() {
        return messageCount;
    }

    @NotNull
    public Pop3Message getMessage(String uid) {
        Pop3Message message = uidToMsgMap.get(uid);
        if (message == null) {
            message = new Pop3Message(uid);
        }
        return message;
    }

    public List<Pop3Message> getMessages(int start, int end, MessageRetrievalListener<Pop3Message> listener)
    throws MessagingException {
        if (start < 1 || end < 1 || end < start) {
            throw new MessagingException(String.format(Locale.US, "Invalid message set %d %d",
                                         start, end));
        }
        try {
            indexMsgNums(start, end);
        } catch (IOException ioe) {
            handleIOException(ioe);
        }
        List<Pop3Message> messages = new ArrayList<>();
        for (int index = start - 1; index < end; index++) {
            Pop3Message message = msgNumToMsgMap.get(index + 1);
            if (message == null) {
                /*
                 * There could be gaps in the message numbers or malformed
                 * responses which lead to "gaps" in msgNumToMsgMap.
                 *
                 * See issue 2252
                 */
                continue;
            }

            messages.add(message);
            if (listener != null) {
                listener.messageFinished(message);
            }
        }
        return messages;
    }

    public boolean areMoreMessagesAvailable(int indexOfOldestMessage) {
        return indexOfOldestMessage > 1;
    }

    /**
     * Ensures that the given message set (from start to end inclusive)
     * has been queried so that uids are available in the local cache.
     */
    private void indexMsgNums(int start, int end) throws MessagingException, IOException {
        int unindexedMessageCount = 0;
        for (int index = start - 1; index < end; index++) {
            if (msgNumToMsgMap.get(index + 1) == null) {
                unindexedMessageCount++;
            }
        }
        if (unindexedMessageCount == 0) {
            return;
        }
        if (Download.sparse(unindexedMessageCount, messageCount)) {
            /*
             * In extreme cases we'll do a UIDL command per message instead of a bulk
             * download.
             */
            for (int index = start - 1; index < end; index++) {
                int msgNum = index + 1;
                Pop3Message message = msgNumToMsgMap.get(msgNum);
                if (message == null) {
                    String response = connection.executeSimpleCommand(numbered(REQUEST_UIDL, msgNum, 0));
                    int[] row = single(response, UID);
                    if (row[0] != msgNum) throw new IOException("Mismatched POP3 message number");
                    indexMessage(msgNum, new Pop3Message(response.substring(row[1], row[2])));
                }
            }
        } else {
            connection.executeSimpleCommand(UIDL_COMMAND);
            listing(UID_ROWS, start, end, (number, text, from, to) -> {
                if (!msgNumToMsgMap.containsKey(number)) {
                    indexMessage(number, new Pop3Message(uid(text, from, to)));
                }
            });
        }
    }

    private void indexUids(List<String> uids)
    throws MessagingException, IOException {
        Set<String> unindexedUids = new HashSet<>();
        for (String uid : uids) {
            if (uidToMsgMap.get(uid) == null) {
                unindexedUids.add(uid);
            }
        }
        if (unindexedUids.isEmpty()) {
            return;
        }
        if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_POP3) {
            Log.d(TAG, "Looking up %d POP3 UIDL entries", unindexedUids.size());
        }
        /*
         * If we are missing uids in the cache the only sure way to
         * get them is to do a full UIDL list. A possible optimization
         * would be trying UIDL for the latest X messages and praying.
         */
        connection.executeSimpleCommand(UIDL_COMMAND);
        listing(UID_ROWS, (number, text, from, to) -> {
            String uid = uid(text, from, to);
            if (unindexedUids.contains(uid)) indexMessage(number, getMessage(uid));
        });
    }

    private void indexMessage(int msgNum, Pop3Message message) {
        if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_POP3) {
            Log.d(TAG, "Indexed POP3 message number %d", msgNum);
        }
        msgNumToMsgMap.put(msgNum, message);
        uidToMsgMap.put(message.getUid(), message);
        uidToMsgNumMap.put(message.getUid(), msgNum);
    }

    /**
     * Fetch the items contained in the FetchProfile into the given set of
     * Messages in as efficient a manner as possible.
     * @param messages Messages to populate
     * @param fp The contents to populate
     */
    public void fetch(List<Pop3Message> messages, FetchProfile fp,
            MessageRetrievalListener<Pop3Message> listener, int maxDownloadSize)
    throws MessagingException {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        List<String> uids = new ArrayList<>();
        for (Pop3Message message : messages) {
            uids.add(message.getUid());
        }
        try {
            indexUids(uids);
        } catch (IOException ioe) {
            handleIOException(ioe);
        }
        try {
            int stage = Download.envelope(fp, listener != null);
            if ((stage & 1) != 0) fetchEnvelope(messages, (stage & 2) != 0 ? listener : null);
        } catch (IOException ioe) {
            handleIOException(ioe);
        }
        for (Pop3Message pop3Message : messages) {
            try {
                switch (Download.body(fp)) {
                    case 1 -> pop3Message.setBody(null);
                    case 2 -> fetchBody(pop3Message, -1);
                    case 3 -> fetchBody(pop3Message, Download.lines(maxDownloadSize));
                    default -> { }
                }
                if (listener != null && (Download.envelope(fp, true) & 4) != 0) {
                    listener.messageFinished(pop3Message);
                }
            } catch (IOException ioe) {
                handleIOException(ioe);
            }
        }
    }

    private void fetchEnvelope(List<Pop3Message> messages,
                               MessageRetrievalListener<Pop3Message> listener)  throws IOException, MessagingException {
        int unsizedMessages = 0;
        for (Pop3Message message : messages) {
            if (message.getSize() == -1) {
                unsizedMessages++;
            }
        }
        if (unsizedMessages == 0) {
            return;
        }
        if (Download.sparse(unsizedMessages, messageCount)) {
            /*
             * In extreme cases we'll do a command per message instead of a bulk request
             * to hopefully save some time and bandwidth.
             */
            for (Pop3Message message : messages) {
                Integer number = uidToMsgNumMap.get(message.getUid());
                if (number == null) throw new IOException("Missing POP3 message number");
                int[] row = single(connection.executeSimpleCommand(numbered(REQUEST_LIST, number, 0)), SIZE);
                if (row[0] != number) throw new IOException("Mismatched POP3 message number");
                message.setSize(row[1]);
                if (listener != null) {
                    listener.messageFinished(message);
                }
            }
        } else {
            Set<String> msgUidIndex = new HashSet<>();
            for (Pop3Message message : messages) {
                msgUidIndex.add(message.getUid());
            }
            connection.executeSimpleCommand(LIST_COMMAND);
            listing(SIZE_ROWS, (number, text, size, unused) -> {
                Pop3Message message = msgNumToMsgMap.get(number);
                if (message != null && msgUidIndex.contains(message.getUid())) {
                    message.setSize(size);
                    if (listener != null) listener.messageFinished(message);
                }
            });
        }
    }

    /**
     * Fetches the body of the given message, limiting the downloaded data to the specified
     * number of lines if possible.
     *
     * If lines is -1 the entire message is fetched. This is implemented with RETR for
     * lines = -1 or TOP for any other value. If the server does not support TOP, RETR is used
     * instead.
     */
    private void fetchBody(Pop3Message message, int lines)
    throws IOException, MessagingException {
        String response = null;
        Integer number = uidToMsgNumMap.get(message.getUid());

        // Try hard to use the TOP command if we're not asked to download the whole message.
        if (lines != -1 && Download.top(connection)) {
            try {
                if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_POP3 && !connection.supportsTop()) {
                    Log.d(TAG, "This server doesn't support the CAPA command. " +
                          "Checking to see if the TOP command is supported nevertheless.");
                }

                response = connection.executeSimpleCommand(numbered(REQUEST_TOP, number, lines));
                // TOP command is supported. Remember this for the next time.
                connection.setSupportsTop(true);
            } catch (Pop3ErrorResponse e) {
                if (Download.topFailure(connection)) {
                    // The TOP command should be supported but something went wrong.
                    throw e;
                } else {
                    if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_POP3) {
                        Log.d(TAG, "The server really doesn't support the TOP " +
                              "command. Using RETR instead.");
                    }

                    // Don't try to use the TOP command again.
                    connection.setTopNotAdvertised(false);
                }
            }
        }

        boolean retrievedWholeMessage = response == null;
        if (retrievedWholeMessage) {
            connection.executeSimpleCommand(numbered(REQUEST_RETR, number, 0));
        }

        int receipt = Download.receipt(retrievedWholeMessage);
        Pop3ResponseInputStream responseBody = new Pop3ResponseInputStream(connection.getInputStream());
        try {
            message.parse(responseBody);
        } catch (MessagingException exception) {
            if ((receipt & 1) != 0) throw exception;
            // TOP may have cut the MIME structure short.
        }
        // A MIME parser may finish before the POP3 multiline response does.
        responseBody.drain();
        if ((receipt & 2) != 0) message.setFlag(Flag.X_DOWNLOADED_FULL, true);
    }

    public void setFlags(List<Pop3Message> messages, final Set<Flag> flags, boolean value)
    throws MessagingException {
        if (!value || !flags.contains(Flag.DELETED)) return;
        List<String> uids = new ArrayList<>();
        for (Pop3Message message : messages) uids.add(message.getUid());
        pop3Store.deleteMessages(name, uids);
    }

    void deleteMessages(List<String> uids) throws MessagingException {
        if (uids.isEmpty()) return;
        try {
            open();
            Set<String> requestedUids = new LinkedHashSet<>(uids);
            Map<String, Integer> numbers = getDeletionSnapshot(requestedUids);
            for (String uid : requestedUids) {
                Integer number = numbers.get(uid);
                if (number != null) {
                    requirePositiveReply(connection.executeSimpleCommand(numbered(REQUEST_DELE, number, 0)));
                }
            }
            // DELE only marks messages. QUIT's positive reply confirms the update.
            requirePositiveReply(connection.executeSimpleCommand(QUIT_COMMAND));
        } catch (Pop3ErrorResponse | IOException failure) {
            throw new MessagingException("POP3 deletion was not confirmed", failure);
        } finally {
            // Disconnect without QUIT on failure, rolling back uncommitted DELE marks.
            if (connection != null) {
                connection.close();
                connection = null;
            }
        }
    }

    private Map<String, Integer> getDeletionSnapshot(Set<String> requestedUids) throws IOException, MessagingException {
        requirePositiveReply(connection.executeSimpleCommand(UIDL_COMMAND));
        Map<String, Integer> numbers = new HashMap<>();
        Set<Integer> seenNumbers = new HashSet<>();
        listing(DELETE_ROWS, (number, text, from, to) -> {
            String uid = uid(text, from, to);
            if (number < 1 || !seenNumbers.add(number)) {
                throw new IOException("Invalid POP3 message number in UID listing");
            }
            if (requestedUids.contains(uid) && numbers.put(uid, number) != null) {
                throw new IOException("Ambiguous POP3 UID listing");
            }
        });
        if (seenNumbers.size() != messageCount) throw new IOException("Incomplete POP3 UID listing");
        return numbers;
    }

    private static void requirePositiveReply(String response) throws IOException {
        if (response == null || !(response.equals("+OK") || response.startsWith("+OK "))) {
            throw new IOException("Invalid POP3 acknowledgement");
        }
    }

    public boolean isFlagSupported(Flag flag) {
        return (flag == Flag.DELETED);
    }

    @Override
    public boolean equals(Object o) {
        if (o instanceof Pop3Folder) {
            return ((Pop3Folder) o).name.equals(name);
        }
        return super.equals(o);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    void requestUidl() throws MessagingException {
        try {
            if (!connection.supportsUidl()) {
                /*
                 * Run an additional test to see if UIDL is supported on the server. If it's not we
                 * can't service this account.
                 */

                /*
                 * If the server doesn't support UIDL it will return a - response, which causes
                 * executeSimpleCommand to throw a MessagingException, exiting this method.
                 */
                connection.executeSimpleCommand(UIDL_COMMAND);
            }
        } catch (IOException e) {
            handleIOException(e);
        }
    }

    private interface Row {
        void accept(int number, byte[] packet, int value, int end) throws IOException;
    }

    private static String uid(byte[] packet, int from, int to) {
        return new String(packet, from, to - from, StandardCharsets.ISO_8859_1);
    }

    private static int validateRows(int count) throws IOException {
        if (count == -2) throw new IOException("POP3 reply contains an invalid numeric field");
        if (count == -3) throw new IOException("POP3 reply is missing a numeric field");
        if (count < 0) throw new IOException("Invalid POP3 listing");
        return count;
    }

    private static int[] single(String packet, int mode) throws IOException {
        int[] row = new int[3];
        if (validateRows(rowsV1(packet, mode, row)) != 1) throw new IOException("Invalid POP3 reply");
        return row;
    }

    private void listing(int mode, Row visitor) throws IOException {
        listing(mode, 1, Integer.MAX_VALUE, visitor);
    }

    // Parse only after all framing for this batch succeeds; no String per row
    // or reconstructed String packet, and no visit from a partial batch.
    private void listing(int mode, int first, int last, Row visitor) throws IOException {
        int[] rows = new int[Pop3Wire.Listing.MAX_ROWS * 3];
        Pop3Wire.Listing listing = new Pop3Wire.Listing();
        while (!listing.done) {
            // An envelope retrieval listener can synchronously reenter between batches.
            int length = listing.readPacket(connection.getInputStream());
            if (length == 0) break;
            int n = validateRows(byteRowsV2(listing.packet, length, mode, first, last, rows));
            for (int i = 0; i < n * 3; i += 3) visitor.accept(rows[i], listing.packet, rows[i + 1], rows[i + 2]);
        }
    }

    private void handleIOException(IOException exception) throws MessagingException {
        Pop3Connection connection = this.connection;
        if (connection != null) {
            connection.close();
        }

        // For now we wrap IOExceptions in a MessagingException
        throw new MessagingException("I/O error", exception);
    }
}
