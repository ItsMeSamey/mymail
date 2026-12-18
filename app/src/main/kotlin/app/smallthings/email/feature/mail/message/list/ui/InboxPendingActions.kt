package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import java.util.UUID

/** Android retains original typed targets; Rust decides whether a reply consumes or dispatches. */
internal class InboxPendingActions {
    enum class Kind(val wire: Int) {
        DELETE(0), SPAM(1), COPY(2), MOVE(3);

        companion object {
            fun picker(operation: InboxRefiling.Operation) = when (operation) {
                InboxRefiling.Operation.COPY -> COPY
                InboxRefiling.Operation.MOVE -> MOVE
            }
        }
    }

    enum class Channel(val wire: Int) { Positive(0), Negative(1), Picker(2) }
    enum class Outcome { Ignore, Consume, Delete, Spam, Refile, RestoreSwipe }

    class DeleteRows(val ids: LongArray, val epochs: LongArray) {
        fun matches(size: Int) = ids.size == size && epochs.size == size
    }

    class Targets(
        val messages: List<MessageReference>,
        val threaded: Boolean,
        val deleteRows: DeleteRows? = null,
    )

    class Request(val kind: Kind, val id: String, val targets: Targets)
    class Receipt(val request: Request, val outcome: Outcome)

    private var current: Request? = null
    private var latestId: String? = null

    fun issue(kind: Kind, targets: Targets): String =
        UUID.randomUUID().toString().also { id -> install(Request(kind, id, targets)) }

    private fun install(request: Request) {
        latestId = request.id
        current = request
    }

    fun currentRequest(): Request? = current

    fun isLatest(request: Request): Boolean = latestId == request.id

    fun retire(expected: Request?) {
        if (expected != null && current === expected) {
            current = null
            latestId = null
        }
    }

    fun consume(kind: Kind, id: String?, channel: Channel, destination: Long? = null): Receipt? {
        val request = current ?: return null
        val size = request.targets.messages.size
        val outcome = InboxRefiling.completion(request.kind, kind, id == request.id, channel, destination,
            size, request.targets.deleteRows?.matches(size) == true)
        if (outcome == Outcome.Ignore) return null
        // Disarm before any listener, transport or view effect. It can synchronously install a new owner.
        current = null
        return Receipt(request, outcome)
    }

    fun save(out: Bundle) {
        val request = current ?: return
        out.putString(STATE_ACTION_KIND, request.kind.name)
        out.putString(STATE_REQUEST_ID, request.id)
        out.putStringArray(STATE_ACTIVE_MESSAGES, request.targets.messages.map(MessageReference::toIdentityString).toTypedArray())
        out.putBoolean(STATE_ACTION_THREADED, request.targets.threaded)
        request.targets.deleteRows?.let {
            out.putLongArray(STATE_DELETE_ROW_IDS, it.ids)
            out.putLongArray(STATE_DELETE_UID_VALIDITIES, it.epochs)
        }
    }

    fun restore(state: Bundle) {
        // Previously issued pickers had IDs; older tokenless confirmations must not be revived.
        val name = state.getString(STATE_ACTION_KIND) ?: state.getString(STATE_LEGACY_FOLDER_OPERATION) ?: return
        val kind = Kind.entries.firstOrNull { it.name == name } ?: return
        val id = state.getString(STATE_REQUEST_ID)?.takeUnless(String::isEmpty) ?: return
        val identities = state.getStringArray(STATE_ACTIVE_MESSAGES) ?: return
        if (identities.isEmpty()) return
        val messages = identities.map { MessageReference.parse(it) ?: return }
        val delete = if (kind == Kind.DELETE) {
            val ids = state.getLongArray(STATE_DELETE_ROW_IDS) ?: return
            val epochs = state.getLongArray(STATE_DELETE_UID_VALIDITIES) ?: return
            DeleteRows(ids, epochs).takeIf { it.matches(messages.size) } ?: return
        } else null
        install(Request(kind, id, Targets(messages, state.getBoolean(STATE_ACTION_THREADED), delete)))
    }

    private companion object {
        const val STATE_ACTION_KIND = "inboxPendingActionKind"
        const val STATE_ACTIVE_MESSAGES = "activeMessages"
        const val STATE_LEGACY_FOLDER_OPERATION = "activeFolderOperation"
        const val STATE_REQUEST_ID = "activeFolderRequestId"
        const val STATE_DELETE_UID_VALIDITIES = "deleteUidValidities"
        const val STATE_DELETE_ROW_IDS = "deleteRowIds"
        const val STATE_ACTION_THREADED = "activeMessagesThreaded"
    }
}
