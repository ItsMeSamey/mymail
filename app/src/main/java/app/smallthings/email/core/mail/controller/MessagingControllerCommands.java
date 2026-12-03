package app.smallthings.email.legacy.controller;


import java.util.List;
import java.util.Map;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.feature.account.AccountId;

import static app.smallthings.email.legacy.controller.Preconditions.requireNotNull;
import static app.smallthings.email.legacy.controller.Preconditions.requireValidUids;


public class MessagingControllerCommands {
    static final String COMMAND_APPEND = "append";
    static final String COMMAND_REPLACE = "replace";
    static final String COMMAND_MARK_ALL_AS_READ = "mark_all_as_read";
    static final String COMMAND_SET_FLAG = "set_flag";
    static final String COMMAND_DELETE = "delete";
    static final String COMMAND_EXPUNGE = "expunge";
    static final String COMMAND_MOVE_OR_COPY = "move_or_copy";
    static final String COMMAND_MOVE_AND_MARK_AS_READ = "move_and_mark_as_read";
    static final String COMMAND_EMPTY_SPAM = "empty_spam";
    static final String COMMAND_EMPTY_TRASH = "empty_trash";

    public abstract static class PendingCommand {
        public long databaseId;


        PendingCommand() { }

        public abstract String getCommandName();
        public abstract void execute(MessagingController controller, AccountId accountId) throws MessagingException;
    }

    /** Older records deserialize with a null scope. Their UID namespace cannot be reconstructed. */
    public abstract static class PendingFolderMutation extends PendingCommand {
        public IncomingMailboxScope mailboxScope;
        public String sourceServerId;
        public String destinationServerId;
        public Long uidValidity;
        public boolean needsReview;
        public String reviewId;
        public List<Long> reportedFolders;
        public boolean transferStarted;
        public boolean transferWithoutUidMap;
        public Long movedUidValidity;
        public Map<String, String> movedUids;

        public abstract long sourceFolderId();
        public boolean affects(long folderId) { return sourceFolderId() == folderId; }
    }

    public static class PendingMoveOrCopy extends PendingFolderMutation {
        public final long srcFolderId;
        public final long destFolderId;
        public final boolean isCopy;
        public final List<String> uids;
        public final Map<String, String> newUidMap;


        public static PendingMoveOrCopy create(long srcFolderId, long destFolderId, boolean isCopy,
                Map<String, String> uidMap) {
            requireValidUids(uidMap);
            return new PendingMoveOrCopy(srcFolderId, destFolderId, isCopy, null, uidMap);
        }

        private PendingMoveOrCopy(long srcFolderId, long destFolderId, boolean isCopy, List<String> uids,
                Map<String, String> newUidMap) {
            this.srcFolderId = srcFolderId;
            this.destFolderId = destFolderId;
            this.isCopy = isCopy;
            this.uids = uids;
            this.newUidMap = newUidMap;
        }

        @Override
        public long sourceFolderId() { return srcFolderId; }

        @Override
        public boolean affects(long folderId) { return super.affects(folderId) || destFolderId == folderId; }

        @Override
        public String getCommandName() {
            return COMMAND_MOVE_OR_COPY;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingMoveOrCopy(this, accountId);
        }
    }

    public static class PendingMoveAndMarkAsRead extends PendingFolderMutation {
        public final long srcFolderId;
        public final long destFolderId;
        public final Map<String, String> newUidMap;


        public static PendingMoveAndMarkAsRead create(long srcFolderId, long destFolderId, Map<String, String> uidMap) {
            requireValidUids(uidMap);
            return new PendingMoveAndMarkAsRead(srcFolderId, destFolderId, uidMap);
        }

        private PendingMoveAndMarkAsRead(long srcFolderId, long destFolderId, Map<String, String> newUidMap) {
            this.srcFolderId = srcFolderId;
            this.destFolderId = destFolderId;
            this.newUidMap = newUidMap;
        }

        @Override
        public long sourceFolderId() { return srcFolderId; }

        @Override
        public boolean affects(long folderId) { return super.affects(folderId) || destFolderId == folderId; }

        @Override
        public String getCommandName() {
            return COMMAND_MOVE_AND_MARK_AS_READ;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingMoveAndRead(this, accountId);
        }
    }

    public static class PendingEmptySpam extends PendingCommand {
        public final long folderId;
        public final String folderServerId;
        public final IncomingMailboxScope mailboxScope;

        public static PendingEmptySpam create(long folderId, String folderServerId, IncomingMailboxScope mailboxScope) {
            requireNotNull(folderServerId);
            return new PendingEmptySpam(folderId, folderServerId, mailboxScope);
        }

        private PendingEmptySpam(long folderId, String folderServerId, IncomingMailboxScope mailboxScope) {
            this.folderId = folderId;
            this.folderServerId = folderServerId;
            this.mailboxScope = mailboxScope;
        }

        @Override
        public String getCommandName() {
            return COMMAND_EMPTY_SPAM;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingEmptySpam(accountId, folderId, folderServerId, mailboxScope);
        }
    }

    public static class PendingEmptyTrash extends PendingCommand {
        public final long folderId;
        public final String folderServerId;
        public final IncomingMailboxScope mailboxScope;

        public static PendingEmptyTrash create(long folderId, String folderServerId, IncomingMailboxScope mailboxScope) {
            requireNotNull(folderServerId);
            return new PendingEmptyTrash(folderId, folderServerId, mailboxScope);
        }

        private PendingEmptyTrash(long folderId, String folderServerId, IncomingMailboxScope mailboxScope) {
            this.folderId = folderId;
            this.folderServerId = folderServerId;
            this.mailboxScope = mailboxScope;
        }

        @Override
        public String getCommandName() {
            return COMMAND_EMPTY_TRASH;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingEmptyTrash(accountId, folderId, folderServerId, mailboxScope);
        }
    }

    public static class PendingSetFlag extends PendingFolderMutation {
        public final long folderId;
        public final boolean newState;
        public final Flag flag;
        public final List<String> uids;


        public static PendingSetFlag create(long folderId, boolean newState, Flag flag, List<String> uids) {
            requireNotNull(flag);
            requireValidUids(uids);
            return new PendingSetFlag(folderId, newState, flag, uids);
        }

        private PendingSetFlag(long folderId, boolean newState, Flag flag, List<String> uids) {
            this.folderId = folderId;
            this.newState = newState;
            this.flag = flag;
            this.uids = uids;
        }

        @Override
        public long sourceFolderId() { return folderId; }

        @Override
        public String getCommandName() {
            return COMMAND_SET_FLAG;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingSetFlag(this, accountId);
        }
    }

    public static class PendingAppend extends PendingCommand {
        public final long folderId;
        public final String uid;


        public static PendingAppend create(long folderId, String uid) {
            requireNotNull(uid);
            return new PendingAppend(folderId, uid);
        }

        private PendingAppend(long folderId, String uid) {
            this.folderId = folderId;
            this.uid = uid;
        }

        @Override
        public String getCommandName() {
            return COMMAND_APPEND;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingAppend(this, accountId);
        }
    }

    public static class PendingReplace extends PendingCommand {
        public final long folderId;
        public final long uploadMessageId;
        public final long deleteMessageId;
        public final String uploadLocalUid;
        public final String uploadMessageIdentity;
        public final String deleteMessageIdentity;


        public static PendingReplace create(long folderId, long uploadMessageId, long deleteMessageId,
                String uploadLocalUid, String uploadMessageIdentity, String deleteMessageIdentity) {
            return new PendingReplace(folderId, uploadMessageId, deleteMessageId, uploadLocalUid,
                    uploadMessageIdentity, deleteMessageIdentity);
        }

        private PendingReplace(long folderId, long uploadMessageId, long deleteMessageId, String uploadLocalUid,
                String uploadMessageIdentity, String deleteMessageIdentity) {
            this.folderId = folderId;
            this.uploadMessageId = uploadMessageId;
            this.deleteMessageId = deleteMessageId;
            this.uploadLocalUid = uploadLocalUid;
            this.uploadMessageIdentity = uploadMessageIdentity;
            this.deleteMessageIdentity = deleteMessageIdentity;
        }

        @Override
        public String getCommandName() {
            return COMMAND_REPLACE;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingReplace(this, accountId);
        }
    }

    public static class PendingMarkAllAsRead extends PendingFolderMutation {
        public boolean localOnly;
        public final long folderId;


        public static PendingMarkAllAsRead create(long folderId) {
            return new PendingMarkAllAsRead(folderId);
        }

        private PendingMarkAllAsRead(long folderId) {
            this.folderId = folderId;
        }

        @Override
        public long sourceFolderId() { return folderId; }

        @Override
        public String getCommandName() {
            return COMMAND_MARK_ALL_AS_READ;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingMarkAllAsRead(this, accountId);
        }
    }

    public static class PendingDelete extends PendingFolderMutation {
        public final long folderId;
        public final List<String> uids;


        public static PendingDelete create(long folderId, List<String> uids) {
            requireValidUids(uids);
            return new PendingDelete(folderId, uids);
        }

        private PendingDelete(long folderId, List<String> uids) {
            this.folderId = folderId;
            this.uids = uids;
        }

        @Override
        public long sourceFolderId() { return folderId; }

        @Override
        public String getCommandName() {
            return COMMAND_DELETE;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingDelete(this, accountId);
        }
    }

    public static class PendingExpunge extends PendingFolderMutation {
        public final long folderId;


        public static PendingExpunge create(long folderId) {
            return new PendingExpunge(folderId);
        }

        private PendingExpunge(long folderId) {
            this.folderId = folderId;
        }

        @Override
        public long sourceFolderId() { return folderId; }

        @Override
        public String getCommandName() {
            return COMMAND_EXPUNGE;
        }

        @Override
        public void execute(MessagingController controller, AccountId accountId) throws MessagingException {
            controller.processPendingExpunge(this, accountId);
        }
    }
}
