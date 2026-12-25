package app.smallthings.email.legacy.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.core.common.mail.Flag;

import static app.smallthings.email.legacy.controller.MessagingControllerCommands.*;

/** Object adapter only. JSON, historical schemas and mailbox evidence belong to Rust. */
public final class PendingCommandSerializer {
    private static final PendingCommandSerializer INSTANCE = new PendingCommandSerializer();
    private PendingCommandSerializer() { MailNativeLibrary.INSTANCE.load(); }
    public static PendingCommandSerializer getInstance() { return INSTANCE; }

    // Ephemeral, nullable UTF-16 slots. Never persist this bridge representation.
    private static native String encodeV1(long id, String name, String[] slots);
    private static native String[] decodeV1(long id, String name, String json);
    static native String draftSuccessorV1(long id, String json, long folder, long revision,
            String identity, long predecessor, String predecessorIdentity);

    // null: hidden, []: bind a review generation, [3]: opaque empty target, [8]: held summary.
    static native String[] reviewV1(long id, String command, String data, long folder, String generation);
    static native int emptyReviewV1(long displayed, long target, boolean foundDisplay, boolean targetMatches);
    static native String reviewRecipeV1(boolean empty);

    public static native String[] flagBatchV1(String name, boolean threads, boolean value, int count);
    static native String markAllReadV1();

    public static int journalPlan(int operation, boolean emptyReview) {
        return JournalPlans.BY_OPERATION[(operation << 1) + (emptyReview ? 1 : 0)];
    }

    private static final class JournalPlans {
        static final byte[] BY_OPERATION = journalPlanV1();
    }

    private static native byte[] journalPlanV1();


    // Only command kinds and observations cross this boundary, never account or message data.
    static native int beginV1(String name, boolean mutation, boolean held, boolean affected, boolean reported);
    static native int settleV1(boolean mutation, int event);
    static native int appendV1(int stage, boolean observed);
    static native int draftInspectV1(boolean present, boolean deleted, boolean body, int successor,
            boolean identity, boolean local, boolean localUidMatches);
    static native int draftProbeV1(boolean unchanged, boolean found, boolean started, boolean deleted, boolean body);
    static native int afterDeleteV1(boolean outbox, boolean local, boolean synced, boolean immediate,
            int policy, boolean markRead, int capability);
    static native int transferV1(int flavor, boolean held, boolean started, boolean omitted, boolean mapped,
            boolean sameSources, boolean uniqueTargets, boolean targets, long validity);
    static native int publicationV1(int flavor, boolean unread, boolean starred);
    static native int trashRouteV1(boolean already, boolean spam, boolean local, boolean onDelete,
            boolean remoteUid, boolean markRead, int supported);
    static native int localActionV1(int action, int route, boolean same, boolean remoteUid, boolean remoteFolders,
            boolean outbox, boolean drafts, boolean trash, boolean immediate);
    // In-place local row IDs only, never message contents or server UIDs.
    static native int rootsV1(long[] pairs);

    String scopeJson(IncomingMailboxScope scope) {
        Writer out = new Writer();
        out.scope(scope);
        return encodeV1(0, null, out.array());
    }

    public <T extends PendingCommand> String serialize(T command) {
        Writer w = new Writer();
        if (command instanceof PendingAppend c) {
            w.add(c.folderId); w.add(c.uid);
        } else if (command instanceof PendingReplace c) {
            w.add(c.folderId); w.add(c.uploadMessageId); w.add(c.deleteMessageId);
            w.add(c.uploadLocalUid); w.add(c.uploadMessageIdentity); w.add(c.deleteMessageIdentity);
        } else if (command instanceof PendingMarkAllAsRead c) {
            w.add(c.folderId); w.add(c.localOnly);
        } else if (command instanceof PendingSetFlag c) {
            w.add(c.folderId); w.add(c.newState); w.add(c.flag == null ? null : c.flag.name()); w.list(c.uids);
        } else if (command instanceof PendingDelete c) {
            w.add(c.folderId); w.list(c.uids);
        } else if (command instanceof PendingExpunge c) {
            w.add(c.folderId);
        } else if (command instanceof PendingMoveOrCopy c) {
            w.add(c.srcFolderId); w.add(c.destFolderId); w.add(c.isCopy); w.list(c.uids); w.map(c.newUidMap);
        } else if (command instanceof PendingMoveAndMarkAsRead c) {
            w.add(c.srcFolderId); w.add(c.destFolderId); w.map(c.newUidMap);
        } else if (command instanceof PendingEmptySpam c) {
            w.add(c.folderId); w.add(c.folderServerId); w.scope(c.mailboxScope);
        } else if (command instanceof PendingEmptyTrash c) {
            w.add(c.folderId); w.add(c.folderServerId); w.scope(c.mailboxScope);
        } else {
            throw new IllegalArgumentException("Unsupported pending command type!");
        }
        if (command instanceof PendingFolderMutation m) {
            w.scope(m.mailboxScope); w.add(m.sourceServerId); w.add(m.destinationServerId);
            w.add(m.uidValidity); w.add(m.needsReview); w.add(m.reviewId); w.list(m.reportedFolders);
            w.add(m.transferStarted); w.add(m.transferWithoutUidMap); w.add(m.movedUidValidity); w.map(m.movedUids);
        }
        return encodeV1(command.databaseId, java.util.Objects.requireNonNull(command.getCommandName()), w.array());
    }

    public PendingCommand unserialize(long databaseId, String name, String data) {
        Reader r = new Reader(decodeV1(databaseId, name, data));
        long folder = r.number();
        PendingCommand command = switch (name) {
            case COMMAND_APPEND -> new PendingAppend(folder, r.next());
            case COMMAND_REPLACE -> new PendingReplace(folder, r.number(), r.number(), r.next(), r.next(), r.next());
            case COMMAND_MARK_ALL_AS_READ -> {
                PendingMarkAllAsRead mark = new PendingMarkAllAsRead(folder);
                mark.localOnly = r.bool();
                yield mark;
            }
            case COMMAND_SET_FLAG -> new PendingSetFlag(folder, r.bool(), r.flag(), r.uids());
            case COMMAND_DELETE -> new PendingDelete(folder, r.uids());
            case COMMAND_EXPUNGE -> new PendingExpunge(folder);
            case COMMAND_MOVE_OR_COPY -> new PendingMoveOrCopy(folder, r.number(), r.bool(), r.uids(), r.map());
            case COMMAND_MOVE_AND_MARK_AS_READ -> new PendingMoveAndMarkAsRead(folder, r.number(), r.map());
            case COMMAND_EMPTY_SPAM -> new PendingEmptySpam(folder, r.next(), r.scope());
            case COMMAND_EMPTY_TRASH -> new PendingEmptyTrash(folder, r.next(), r.scope());
            default -> throw new IllegalArgumentException("Unsupported pending command type!");
        };
        if (command instanceof PendingFolderMutation m) {
            m.mailboxScope = r.scope(); m.sourceServerId = r.next(); m.destinationServerId = r.next();
            m.uidValidity = r.optional(); m.needsReview = r.bool(); m.reviewId = r.next(); m.reportedFolders = r.folders();
            m.transferStarted = r.bool(); m.transferWithoutUidMap = r.bool();
            m.movedUidValidity = r.optional(); m.movedUids = r.map();
        }
        if (r.pos != r.slots.length) throw new IllegalArgumentException("Unexpected pending command fields");
        command.databaseId = databaseId;
        return command;
    }

    private static final class Writer {
        final ArrayList<String> slots = new ArrayList<>();
        String[] array() { return slots.toArray(new String[0]); }
        void add(Object v) { slots.add(v == null ? null : v.toString()); }

        void list(List<?> list) {
            add(list == null ? null : list.size());
            if (list != null) for (Object value : list) add(value);
        }

        void map(Map<String, String> map) {
            add(map == null ? null : map.size());
            if (map != null) map.forEach((k, v) -> { add(k); add(v); });
        }

        void scope(IncomingMailboxScope s) {
            if (s == null) { add(null); return; }
            if (s.unrecognizedJson != null) { add(0); add(s.unrecognizedJson); return; }
            if (s.version != 1) throw new IllegalArgumentException("Missing mailbox evidence");
            add(1); add(s.protocol); add(s.host); add(s.port); add(s.security); add(s.authentication);
            add(s.username); add(s.certificateAlias); add(s.autoDetectNamespace); add(s.pathPrefix); add(s.folderDelimiter);
        }
    }

    private static final class Reader {
        final String[] slots;
        int pos;
        Reader(String[] slots) { this.slots = slots; }
        String next() { return slots[pos++]; }
        long number() { return Long.parseLong(next()); }
        Long optional() { String v = next(); return v == null ? null : Long.valueOf(v); }
        boolean bool() {
            return switch (next()) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException("Invalid pending state");
            };
        }
        Flag flag() { String v = next(); return v == null ? null : Flag.valueOf(v); }
        int length() { String v = next(); return v == null ? -1 : Integer.parseInt(v); }

        List<String> uids() {
            int n = length();
            if (n < 0) return null;
            List<String> ids = new ArrayList<>(n);
            while (n-- > 0) ids.add(next());
            return ids;
        }

        List<Long> folders() {
            int n = length();
            if (n < 0) return null;
            List<Long> ids = new ArrayList<>(n);
            while (n-- > 0) ids.add(optional());
            return ids;
        }

        Map<String, String> map() {
            int n = length();
            if (n < 0) return null;
            Map<String, String> map = new LinkedHashMap<>();
            while (n-- > 0) map.put(next(), next());
            return map;
        }

        IncomingMailboxScope scope() {
            return switch (length()) {
                case -1 -> null;
                case 0 -> new IncomingMailboxScope(next(), null, null, 0, null, null, null, null, false, null, null);
                case 1 -> new IncomingMailboxScope(null, next(), next(), Integer.parseInt(next()), next(), next(),
                        next(), next(), bool(), next(), next());
                default -> throw new IllegalArgumentException("Invalid mailbox evidence");
            };
        }
    }
}
