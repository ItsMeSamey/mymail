package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.ImapFetchExchange
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.legacy.mail.Body
import app.smallthings.email.legacy.mail.DefaultBodyFactory
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.LegacyMailLib
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.filter.EOLConvertingOutputStream
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeHeader
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.MimeParameterEncoder
import app.smallthings.email.legacy.mail.internet.MimeUtility
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log

private const val TAG = "RealImapFolder"

internal class RealImapFolder(
    private val internalImapStore: InternalImapStore,
    private val connectionManager: ImapConnectionManager,
    override val serverId: String,
) : ImapFolder {
    private var uidNext = -1L
    internal var connection: ImapConnection? = null
        private set
    private var exists = false
    private var inSearch = false
    private var canCreateKeywords = false
    private var uidValidity: Long? = null

    /**
     * Specifies whether the folder was opened in read-only or read-write mode based on the tagged OK response to
     * the SELECT or EXAMINE command (READ-ONLY or READ-WRITE).
     *
     * Most of the time this will match the [mode] value. But it's possible for the SELECT command to open a folder in
     * read-only mode. See RFC 3501, section 6.3.1.
     *
     * Note: Currently unused.
     */
    private var serverOpenMode: OpenMode? = null

    override var messageCount = -1
        private set

    /**
     * The [OpenMode] value that was passed when this folder was [opened][open].
     */
    override var mode: OpenMode? = null
        private set

    override val isOpen: Boolean
        get() = connection != null

    override val supportsUidPlus: Boolean get() = connection.hasCapability(Capabilities.UID_PLUS)

    override fun getUidValidity(): Long? {
        check(isOpen) { "ImapFolder needs to be open" }
        return uidValidity
    }

    private fun wireName(connection: ImapConnection): String {
        // Opening the issuing connection can negotiate UTF-8 and publish the namespace prefix.
        connection.open()
        val logicalName = logicalImapMailboxName(serverId, internalImapStore.combinedPrefix.orEmpty())
        return FolderNameCodec.encode(logicalName, connection.isUtf8AcceptCapable)
    }

    @Throws(MessagingException::class, IOException::class)
    private fun executeSimpleCommand(command: String): List<ImapResponse> {
        return handleUntaggedResponses(connection!!.executeSimpleCommand(command))
    }

    /**
     * Opens the folder in either read-only or read-write mode.
     *
     * When [OpenMode.READ_ONLY] is passed the EXAMINE command is used to open the folder.
     * When [OpenMode.READ_WRITE] is passed the SELECT command is used to open the folder.
     */
    @Throws(MessagingException::class)
    override fun open(mode: OpenMode) {
        internalOpen(mode)

        if (messageCount == -1) {
            throw MessagingException("Did not find message count during open")
        }
    }

    @Throws(MessagingException::class)
    private fun internalOpen(mode: OpenMode): List<ImapResponse> {
        if (isOpen && this.mode == mode) {
            // Make sure the connection is valid. If it's not we'll close it down and continue on to get a new one.
            try {
                return executeSimpleCommand(Commands.NOOP)
            } catch (ioe: IOException) {
                /* don't throw */
                ioExceptionHandler(connection, ioe)
            }
        }

        connectionManager.releaseConnection(connection)

        val issuing = synchronized(this) {
            connectionManager.getConnection().also { connection = it }
        }

        try {
            val command = MailBackend.select(wireName(issuing), mode == OpenMode.READ_WRITE)
            uidValidity = null
            val responses = handleUntaggedResponses(issuing.executeSimpleCommand(command))

            this.mode = mode

            for (row in responses) {
                when (row.replyView() and 255) {
                    12 -> uidValidity = row.getList(1).getLong(1)
                    13 -> PermanentFlagsResponse.from(row)?.let {
                        internalImapStore.getPermanentFlagsIndex().addAll(it.flags)
                        canCreateKeywords = it.canCreateKeywords()
                    }
                }
            }
            SelectOrExamineResponse.parse(responses.last())?.let {
                if (it.hasOpenMode()) serverOpenMode = it.openMode
            }
            exists = true

            return responses
        } catch (ioe: IOException) {
            throw ioExceptionHandler(connection, ioe)
        } catch (me: MessagingException) {
            Log.e(TAG, me, "Unable to open connection for %s", logId)
            throw me
        }
    }

    override fun close() {
        messageCount = -1

        if (!isOpen) {
            return
        }

        synchronized(this) {
            // If we are mid-search and we get a close request, we gotta trash the connection.
            if (inSearch && connection != null) {
                Log.i(TAG, "IMAP search was aborted, shutting down connection.")
                connection!!.close()
            } else {
                connectionManager.releaseConnection(connection)
            }

            connection = null
        }
    }

    @Throws(MessagingException::class)
    override fun exists(): Boolean = exists || mailbox(null, null)

    @Throws(MessagingException::class)
    override fun create(folderType: FolderType): Boolean = mailbox(folderType, null)

    override fun create(folderType: FolderType, beforeCommand: () -> Unit): Boolean =
        mailbox(folderType, beforeCommand)

    // STATUS and CREATE work on an unselected socket as well. Resolve the
    // negotiated name before crossing CREATE's irreversible-command fence.
    private fun mailbox(type: FolderType?, beforeCommand: (() -> Unit)?): Boolean {
        val issuing = synchronized(this) { connection ?: connectionManager.getConnection() }
        var issued = false
        return try {
            val name = wireName(issuing)
            val command = if (type == null) MailBackend.status(name) else {
                val special = issuing.hasCapability(Capabilities.CREATE_SPECIAL_USE)
                MailBackend.create(name, type.nativeRole, special)
            }
            beforeCommand?.invoke()
            issued = true
            val rows = issuing.executeSimpleCommand(command)
            if (type == null) {
                exists = true
                true
            } else rows.any { ImapResponseParser.equalsIgnoreCase(it[0], Responses.OK) }
        } catch (e: NegativeImapResponseException) {
            if (beforeCommand != null && !issued) throw e
            if (type != null) Log.e(TAG, e, "Unable to create folder for %s", logId)
            false
        } catch (e: IOException) {
            throw ioExceptionHandler(issuing, e)
        } finally {
            if (connection == null) connectionManager.releaseConnection(issuing)
        }
    }

    @Throws(MessagingException::class)
    override fun copyMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>? =
        copyWithReceipt(messages, folder)?.completeMappingFor(messages)

    override fun copyWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? {
        require(folder is RealImapFolder) { "'folder' needs to be a RealImapFolder instance" }
        if (messages.isEmpty()) return null
        checkOpen()
        return transfer(messages, folder, move = false)
    }

    @Throws(MessagingException::class)
    override fun moveMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>? =
        moveWithReceipt(messages, folder)?.completeMappingFor(messages)

    override fun moveWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? {
        if (messages.isEmpty()) return null
        checkOpenWithWriteAccess()
        if (MailBackend.directMove(connection.hasCapability(Capabilities.MOVE))) {
            require(folder is RealImapFolder) { "'folder' needs to be a RealImapFolder instance" }
            return transfer(messages, folder, move = true)
        }
        val uids = messages.map { it.uid }
        val receipt = copyWithReceipt(messages, folder)
        // A missing COPYUID is legal. A partial or contradictory one must
        // never authorize removing all sources.
        if (!MailBackend.deleteAfterCopy(receipt != null, receipt?.completeMappingFor(messages) != null)) return receipt
        setFlags(messages, setOf(Flag.DELETED), true)
        expungeUidsAfterDelete(uids)
        return receipt
    }

    private fun transfer(messages: List<ImapMessage>, folder: RealImapFolder, move: Boolean): ImapMoveReceipt? {
        val ids = messages.mapTo(linkedSetOf()) { it.uid.toLong() }
        val issuing = checkNotNull(connection)
        return withIo {
            val target = MailBackend.wireTarget(folder.wireName(issuing))
            val rows = issuing.executeCommandWithIdSet(if (move) Commands.UID_MOVE else Commands.UID_COPY, target, ids)
            UidCopyResponse.parse(rows, move, messages.mapTo(mutableSetOf()) { it.uid })
        }
    }

    private inline fun <T> withIo(operation: () -> T): T = try {
        operation()
    } catch (e: IOException) {
        throw ioExceptionHandler(connection, e)
    }

    private fun getRemoteMessageCount(flagged: Boolean): Int {
        checkOpen()
        return withIo {
            SearchResponse.countAtoms(executeSimpleCommand(MailBackend.searchCount(flagged)))
        }
    }

    @get:Throws(MessagingException::class)
    val unreadMessageCount: Int get() = getRemoteMessageCount(flagged = false)

    @get:Throws(MessagingException::class)
    val flaggedMessageCount: Int get() = getRemoteMessageCount(flagged = true)

    @get:Throws(MessagingException::class)
    internal val highestUid: Long
        get() = withIo {
            try {
                SearchResponse.highest(executeSimpleCommand(MailBackend.highestUid())) ?: -1L
            } catch (_: NegativeImapResponseException) { -1L }
        }

    override fun getMessage(uid: String) = ImapMessage(uid)

    @Throws(MessagingException::class)
    override fun getMessages(
        start: Int, end: Int, earliestDate: Date?, listener: MessageRetrievalListener<ImapMessage>?,
    ): List<ImapMessage> {
        if (start < 1 || end < start) throw MessagingException("Invalid message set $start $end")
        checkOpen()
        val query = MailBackend.searchRange(start, end, since(earliestDate))
        return lookup(listener) { this.executeSimpleCommand(query) }
    }

    private fun since(date: Date?) = date?.let { RFC3501_DATE.get()!!.format(it) }

    @Throws(IOException::class, MessagingException::class)
    override fun areMoreMessagesAvailable(indexOfOldestMessage: Int, earliestDate: Date?): Boolean {
        checkOpen()
        if (indexOfOldestMessage == 1) return false
        val date = since(earliestDate)
        var page = 0
        while (true) {
            val query = MailBackend.older(indexOfOldestMessage, page++, date) ?: return false
            if (SearchResponse.firstUid(executeSimpleCommand(query)) != null) return true
        }
    }

    @Throws(MessagingException::class)
    internal fun getMessages(
        mesgSeqs: Set<Long>, includeDeleted: Boolean, listener: MessageRetrievalListener<ImapMessage>?,
    ): List<ImapMessage> {
        checkOpen()
        return lookup(listener) {
            executeCommandWithIdSet(Commands.UID_SEARCH, if (includeDeleted) "" else " NOT DELETED", mesgSeqs)
        }
    }

    @Throws(MessagingException::class)
    internal fun getMessagesFromUids(mesgUids: List<String>): List<ImapMessage> {
        checkOpen()
        val ids = mesgUids.mapTo(linkedSetOf()) { it.toLong() }
        return lookup(null) { executeCommandWithIdSet("UID SEARCH UID", "", ids) }
    }

    // These lookups deliberately bypass handleUntaggedResponses, like the
    // original selected-connection calls. Keep delivery in the I/O scope.
    private inline fun lookup(
        listener: MessageRetrievalListener<ImapMessage>?, query: ImapConnection.() -> List<ImapResponse>,
    ): List<ImapMessage> = withIo {
        SearchResponse.parse(connection!!.query()).newest().map { uid ->
            ImapMessage(uid).also { listener?.messageFinished(it) }
        }
    }

    @Throws(MessagingException::class)
    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    override suspend fun fetch(
        messages: List<ImapMessage>,
        fetchProfile: FetchProfile,
        listener: FetchListener?,
        maxDownloadSize: Int,
    ) {
        if (messages.isEmpty()) {
            return
        }

        checkOpen()

        val messageMap = messages.associateBy { it.uid }
        val request = MailBackend.fetchRequest(fetchProfile, maxDownloadSize)
        val fields = request.fields
        // Preserve the original UID snapshot when callbacks can run between
        // windows, including the last-owner semantics of repeated UIDs.
        val uids = if (messages.size > request.window) messages.map { it.uid } else null
        val processedUids = if (listener != null) mutableSetOf<String>() else null
        var windowStart = 0
        while (windowStart < messages.size) {
            val windowEnd = windowStart + min(request.window, messages.size - windowStart)
            val window = uids?.subList(windowStart, windowEnd)
            val expected = window?.toSet() ?: messageMap.keys
            try {
                val command = buildString(fields.length + (windowEnd - windowStart) * 11 + 16) {
                    append("UID FETCH ")
                    if (window == null) messages.joinTo(this, ",") { it.uid } else window.joinTo(this, ",")
                    append(" (").append(fields).append(')')
                }
                val callback = if (request.stream) {
                    FetchBodyCallback(expected, "", request.partial, DefaultBodyFactory()) { input, factory ->
                        MimeMessage.parseMimeMessage(input, false, factory)
                    }
                } else null
                val received = if (callback == null && listener != null) mutableListOf<ImapMessage>() else null
                val bodies = if (callback != null) mutableMapOf<String, FetchBodyCallback.Candidate>() else null
                callback.use {
                    readFetchResponses(command, callback) { list ->
                        val uid = list.getKeyedValue("UID") as? String ?: return@readFetchResponses
                        if (uid !in expected) return@readFetchResponses
                        val message = messageMap.getValue(uid)
                        val literal = handleFetchResponse(message, list)
                        val strict = callback == null && listener is SectionReceiptListener
                        val required = (if (strict && FetchProfile.Item.ENVELOPE in fetchProfile) 2 else 0) or
                            (if (strict && FetchProfile.Item.STRUCTURE in fetchProfile) 4 else 0)
                        val observed = (if (literal is String) 2 else 0) or
                            (if (required and 4 != 0 && list.getKeyedValue("BODYSTRUCTURE") is ImapList) 4 else 0) or
                            (if (callback != null) 8 else 0)
                        when (ImapFetchExchange.delivery(required, observed)) {
                            0 -> Unit
                            1 -> received?.add(message)
                            2 -> {
                                message.parse((literal as String).byteInputStream())
                                received?.add(message)
                            }
                            3 -> checkNotNull(callback).bodyFor(list, uid)?.let { checkNotNull(bodies)[uid] = it }
                            else -> error("Invalid FETCH delivery")
                        }
                    }
                    if (callback != null && bodies != null) {
                        if (!ImapFetchExchange.canAdopt(part = false, partial = listener != null, complete = bodies.size == expected.size)) {
                            throw MessagingException("Requested message body was unavailable")
                        }
                        for ((uid, candidate) in bodies) {
                            val message = messageMap.getValue(uid)
                            message.adoptMimeContent(candidate.value as MimeMessage)
                            listener?.onFetchResponse(message, checkNotNull(processedUids).add(uid))
                            callback.adopt(candidate)
                        }
                    }
                }
                for (message in received.orEmpty()) {
                    listener?.onFetchResponse(message, checkNotNull(processedUids).add(message.uid))
                }
            } catch (ioe: IOException) {
                throw ioExceptionHandler(connection, ioe)
            }

            windowStart = windowEnd
        }
    }

    @Throws(MessagingException::class)
    override fun fetchPart(
        message: ImapMessage,
        part: Part,
        bodyFactory: BodyFactory,
        maxDownloadSize: Int,
    ) {
        checkOpen()

        val partId = part.serverExtra ?: throw MessagingException("Missing message part identifier")

        val partial = MailBackend.fetchStep(Receive.PARTIAL, maxDownloadSize, head = partId) == 1
        val fetch = if (partial) "BODY.PEEK[TEXT]<0.$maxDownloadSize>" else "BODY.PEEK[$partId]"

        try {
            val command = "UID FETCH ${message.uid} (UID $fetch)"
            val callback = FetchBodyCallback(setOf(message.uid), partId, partial, bodyFactory) { input, factory ->
                val encoding = part.getHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING).firstOrNull()
                val type = part.getHeader(MimeHeader.HEADER_CONTENT_TYPE).firstOrNull()
                factory.createBody(encoding, type, input)
            }
            var fetched: FetchBodyCallback.Candidate? = null
            callback.use {
                readFetchResponses(command, callback) { list ->
                    val uid = list.getKeyedValue("UID") as? String ?: return@readFetchResponses
                    if (uid == message.uid) {
                        val result = callback.bodyFor(list, uid)
                        if (result != null) fetched = result
                    }
                }
                if (!ImapFetchExchange.canAdopt(part = true, partial = false, complete = fetched != null)) {
                    throw MessagingException("Requested message part was unavailable")
                }
                val candidate = checkNotNull(fetched)
                MimeMessageHelper.setBody(part, candidate.value as Body)
                callback.adopt(candidate)
            }
        } catch (ioe: IOException) {
            throw ioExceptionHandler(connection, ioe)
        }
    }

    private inline fun readFetchResponses(command: String, callback: FetchBodyCallback?, onFetch: (ImapList) -> Unit) {
        val current = checkNotNull(connection)
        val tag = current.sendCommand(command, false)
        var completed = false
        try {
            while (true) {
                val response = current.readResponse(callback)
                val data = response.getKeyedValue("FETCH") as? ImapList
                val head = response.firstOrNull() as? String
                val facts = (if (!response.isTagged) 0 else if (response.tag == tag) 3 else 1) or
                    (if (response.isContinuationRequested) 4 else 0) or (if (data != null) 8 else 0) or
                    (if (data != null && (head?.toLongOrNull() ?: 0L) > 0L) 16 else 0)
                when (ImapFetchExchange.reply(facts, response.size, head)) {
                    0 -> handleUntaggedResponse(response)
                    1 -> { completed = true; return }
                    2 -> { completed = true; throw MessagingException("IMAP FETCH was rejected") }
                    3 -> throw IOException("Unexpected FETCH response tag")
                    4 -> throw IOException("Unexpected response during FETCH")
                    5 -> throw IOException("Invalid IMAP FETCH response")
                    6 -> {
                        onFetch(checkNotNull(data))
                        callback?.finishResponse()
                    }
                    else -> throw IOException("Invalid FETCH action")
                }
            }
        } catch (e: ImapResponseParserException) {
            throw IOException("Unable to parse FETCH response", e)
        } finally {
            // A failed callback or mismatched tag leaves unread bytes belonging to this command.
            if (!completed) current.close()
        }
    }

    // Preserve platform mutations in wire-client order. The callback, not
    // this metadata view, owns streamed BODY data and its temporary files.
    private fun handleFetchResponse(message: ImapMessage, row: ImapList): Any? {
        row.getKeyedList("FLAGS")?.let { flags ->
            for (index in flags.indices) {
                val flag = MailBackend.readFlag(flags.getString(index)) ?: continue
                message.setFlag(flag, true)
                if (flag == Flag.FORWARDED) internalImapStore.getPermanentFlagsIndex().add(flag)
            }
        }
        val date = row.findKey("INTERNALDATE")
        if (date >= 0) message.internalDate = row.getDate(date + 1)
        val size = row.findKey("RFC822.SIZE")
        if (size >= 0) message.setSize(row.getNumber(size + 1))
        row.getKeyedList("BODYSTRUCTURE")?.let { structure ->
            try {
                applyStructure(structure, message)
            } catch (e: MessagingException) {
                if (LegacyMailLib.isDebug()) Log.d(TAG, e, "Error handling message for %s", logId)
                message.body = null
            }
        }
        val body = row.findKey("BODY")
        if (body < 0) return null
        val value = row.getOrNull(body + 2)
        return if (value is String && value.startsWith('<') && body + 3 < row.size) row[body + 3] else value
    }

    private fun handleUntaggedResponses(responses: List<ImapResponse>): List<ImapResponse> {
        for (response in responses) {
            handleUntaggedResponse(response)
        }
        return responses
    }

    private fun handleUntaggedResponse(response: ImapResponse) {
        if (response.isTagged || response.size < 2) return
        when (response.replyView() and 255) {
            9 -> messageCount = response.getNumber(0)
            10 -> if (messageCount > 0) messageCount--
            11 -> uidNext = response.getList(1).getLong(1)
        }
    }

    // Platform frames own MIME objects. The native cursor selects descent,
    // subtype closure or a leaf's disposition offset. One path buffer avoids
    // retaining every prefix and no server nesting consumes the JVM stack.
    private fun structureStep(row: ImapList, pos: Int): Int {
        val shape = when {
            pos == row.size -> 2
            row[pos] is ImapList -> 1
            else -> 0
        }
        return ImapFetchExchange.node(pos, shape, row.getOrNull(0) as? String, row.getOrNull(1) as? String)
    }

    private fun applyStructure(root: ImapList, message: ImapMessage) {
        var step = structureStep(root, 0)
        if (step in 7..9) return applyLeaf(root, message, "TEXT", step)
        class Frame(val row: ImapList, val part: Part, val mark: Int) {
            var child = 0
            var multipart: MimeMultipart? = null
        }
        val parents = ArrayDeque<Frame>()
        val path = StringBuilder()
        var frame = Frame(root, message, 0)
        while (true) {
            val row = frame.row
            val pos = frame.child
            when (step) {
                1 -> {
                    if (frame.multipart == null) frame.multipart = MimeMultipart.newInstance()
                    parents.addLast(frame)
                    val mark = path.length
                    if (mark != 0) path.append('.')
                    frame.child++
                    path.append(frame.child)
                    frame = Frame(row.getList(pos), MimeBodyPart(), mark)
                    step = structureStep(frame.row, 0)
                    continue
                }
                2, 3 -> {
                    val multipart = checkNotNull(frame.multipart)
                    if (step == 2) multipart.setSubType(row.getString(pos).lowercase())
                    MimeMessageHelper.setBody(frame.part, multipart)
                }
                7, 8, 9 -> applyLeaf(row, frame.part, path.toString(), step)
                else -> throw MessagingException("Invalid BODYSTRUCTURE action")
            }
            val parent = parents.removeLastOrNull() ?: return
            checkNotNull(parent.multipart).addBodyPart(frame.part as MimeBodyPart)
            path.setLength(frame.mark)
            frame = parent
            step = structureStep(frame.row, frame.child)
        }
    }

    private fun applyLeaf(row: ImapList, part: Part, id: String, offset: Int) {
        val type = "${row.getString(0)}/${row.getString(1)}".lowercase()
        val params = row[2] as? ImapList
        val encoding = row.getString(5)
        val size = row.getNumber(6)
        if (offset == 7) throw MessagingException("BODYSTRUCTURE message/rfc822 not yet supported.")
        part.setHeader(MimeHeader.HEADER_CONTENT_TYPE, MimeParameterEncoder.bodyStructure(type, params, lowerNames = false))

        val extension = row.getOrNull(offset) as? ImapList
        val base = if (extension.isNullOrEmpty()) "" else {
            val kind = extension.getString(0)
            if ("NIL".equals(kind, ignoreCase = true)) "" else kind.lowercase()
        }
        val disposition = MimeParameterEncoder.bodyStructure(base, extension?.getOrNull(1) as? ImapList, lowerNames = true)
        val sized = if (MimeUtility.getHeaderParameter(disposition, "size") == null) {
            MimeParameterEncoder.encode(disposition, mapOf("size" to size.toString()))
        } else disposition
        part.setHeader(MimeHeader.HEADER_CONTENT_DISPOSITION, sized)
        part.setHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING, encoding)
        if (part is ImapMessage) part.setSize(size)
        part.serverExtra = id
    }

    @Throws(MessagingException::class)
    override fun appendMessages(messages: List<Message>): Map<String, String>? {
        checkOpenWithWriteAccess()
        val connection = checkNotNull(this.connection)

        return try {
            val uidMap: MutableMap<String, String> = HashMap()
            for (message in messages) {
                val messageSize = message.calculateSize()

                val escapedFolderName = MailBackend.wireTarget(wireName(connection))
                val combinedFlags = ImapUtility.combineFlags(message.flags, supportsForwarded())
                val command = "APPEND $escapedFolderName ($combinedFlags) {$messageSize}"
                connection.sendCommand(command, false)

                var response: ImapResponse
                do {
                    response = connection.readResponse()

                    handleUntaggedResponse(response)

                    if (response.isContinuationRequested) {
                        val eolOut = EOLConvertingOutputStream(connection.outputStream)
                        message.writeTo(eolOut)
                        eolOut.write('\r'.code)
                        eolOut.write('\n'.code)
                        eolOut.flush()
                    }
                } while (response.tag == null)

                val view = response.replyView()
                if (view and 0x2000 == 0) throw NegativeImapResponseException("APPEND failed", listOf(response))
                val code = response.getOrNull(1) as? ImapList
                // Preserve the original typed access on malformed, long codes:
                // non-string code names must not become fallback lookups.
                if (code != null && code.size >= 3 && !code.isString(0)) code.getString(0)
                val assigned = if (view and 0x8000 != 0) checkNotNull(code).getString(2).ifEmpty { null } else null
                val uid = assigned ?: run {
                    val found = message.getHeader("Message-ID").firstOrNull()?.let { getUidFromMessageId(it) }
                    if (LegacyMailLib.isDebug()) Log.d(TAG, "Message UID lookup succeeded: %s for %s", found != null, logId)
                    found
                }
                if (uid != null) {
                    uidMap[message.uid] = uid
                    message.uid = uid
                }
            }
            uidMap.ifEmpty { null }
        } catch (ioe: IOException) {
            throw ioExceptionHandler(connection, ioe)
        }
    }

    @Synchronized
    @Throws(MessagingException::class)
    override fun deleteDraftIfIdentityMatches(messageId: String, expectedUid: String) {
        checkOpenWithWriteAccess()
        val selected = checkNotNull(connection)
        val selectedGeneration = selected.connectionGeneration
        val selectedUidValidity = uidValidity

        val foundUid = getUniqueUidFromMessageId(messageId) ?: return
        if (foundUid != expectedUid) throw MessagingException("Previous draft UID changed")
        if (connection !== selected || !selected.isConnected || selected.connectionGeneration != selectedGeneration ||
            uidValidity != selectedUidValidity
        ) {
            throw MessagingException("Draft folder session changed before deletion")
        }

        // A closed RealImapConnection cannot reopen; neither deleteMessages nor its UID commands reselect a folder.
        deleteMessages(listOf(getMessage(foundUid)))
    }

    @Throws(MessagingException::class)
    override fun getUniqueUidFromMessageId(messageId: String): String? {
        try {
            val command = MailBackend.searchMessageId(messageId)
            val uid = SearchResponse.parseStrict(executeSimpleCommand(command)).uniqueUid() ?: return null

            val response = executeSimpleCommand("UID FETCH " + uid + " (UID BODY.PEEK[HEADER.FIELDS (MESSAGE-ID)])")
            var receipt = 0
            var headers: String? = null
            for (reply in response) {
                if (reply.isTagged || reply.size < 3 || !ImapResponseParser.equalsIgnoreCase(reply[1], "FETCH")) continue
                val row = reply[2] as? ImapList ?: continue
                if (row.getKeyedValue("UID") != uid) continue
                val body = row.findKey("BODY")
                if (body < 0) continue
                val value = row.getOrNull(body + 2) as? String
                receipt = MailBackend.draftHeaderReceipt(receipt, value != null)
                if (receipt != 1) break
                headers = value
            }
            if (receipt != 1 || headers == null) throw MessagingException("Missing draft identity header response")

            val message = getMessage(uid)
            message.parse(headers.byteInputStream())
            if (message.getHeader("Message-ID").singleOrNull()?.trim() != messageId) {
                throw MessagingException("Draft identity header did not match")
            }
            return uid
        } catch (e: IOException) {
            throw ioExceptionHandler(connection, e)
        }
    }

    @Throws(MessagingException::class)
    override fun getUidFromMessageId(messageId: String): String? {
        if (LegacyMailLib.isDebug()) {
            Log.d(TAG, "Looking up UID by Message-ID for %s", logId)
        }

        val command = MailBackend.searchMessageId(messageId)
        val imapResponses = try {
            executeSimpleCommand(command)
        } catch (ioe: IOException) {
            throw ioExceptionHandler(connection, ioe)
        }

        return SearchResponse.firstUid(imapResponses)?.toString()
    }

    @Throws(MessagingException::class)
    override fun deleteMessages(messages: List<ImapMessage>) {
        checkOpenWithWriteAccess()

        setFlags(messages, setOf(Flag.DELETED), true)

        if (internalImapStore.config.isExpungeImmediately()) {
            val uids = messages.map { it.uid }
            expungeUids(uids)
        }
    }

    @Throws(MessagingException::class)
    override fun deleteAllMessages() {
        checkOpenWithWriteAccess()

        setFlagsForAllMessages(setOf(Flag.DELETED), true)

        if (internalImapStore.config.isExpungeImmediately()) {
            expunge()
        }
    }

    @Throws(MessagingException::class)
    override fun expunge() {
        checkOpenWithWriteAccess()

        withIo { executeSimpleCommand("EXPUNGE") }
    }

    override fun expungeUids(uids: List<String>) {
        checkOpenWithWriteAccess()
        expungeUids(uids, fullExpungeFallback = true)
    }

    private fun expungeUidsAfterDelete(uids: List<String>) {
        expungeUids(uids, fullExpungeFallback = internalImapStore.config.isExpungeImmediately())
    }

    private fun expungeUids(uids: List<String>, fullExpungeFallback: Boolean) {
        require(uids.isNotEmpty()) { "expungeUids() must be called with a non-empty set of UIDs" }

        withIo {
            when (MailBackend.expunge(connection!!.isUidPlusCapable, fullExpungeFallback)) {
                4 -> {
                    val ids = uids.mapTo(linkedSetOf()) { it.toLong() }
                    connection!!.executeCommandWithIdSet(Commands.UID_EXPUNGE, "", ids)
                }
                5 -> executeSimpleCommand("EXPUNGE")
                0 -> Log.v(TAG, "Server cannot expunge %d selected messages individually", uids.size)
                else -> error("Invalid expunge action")
            }
        }
    }

    private fun supportsForwarded() = canCreateKeywords ||
        internalImapStore.getPermanentFlagsIndex().contains(Flag.FORWARDED)

    @Throws(MessagingException::class)
    override fun setFlagsForAllMessages(flags: Set<Flag>, value: Boolean) {
        checkOpenWithWriteAccess()
        withIo { executeSimpleCommand(MailBackend.writeFlags(flags, supportsForwarded(), value, all = true)) }
    }

    @Throws(MessagingException::class)
    override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
        checkOpenWithWriteAccess()
        val uids = messages.mapTo(linkedSetOf<Long>()) { it.uid.toLong() }
        val commandSuffix = MailBackend.writeFlags(flags, supportsForwarded(), value)
        withIo { connection!!.executeCommandWithIdSet(Commands.UID_STORE, commandSuffix, uids) }
    }

    private fun checkOpen() {
        check(isOpen) { "IMAP folder is not open." }
    }

    private fun checkOpenWithWriteAccess() {
        checkOpen()
        check(mode == OpenMode.READ_WRITE) { "IMAP folder needs to be opened for read-write access." }
    }

    private fun ioExceptionHandler(connection: ImapConnection?, ioe: IOException): MessagingException {
        Log.e(TAG, ioe, "IOException for %s", logId)
        connection?.close()
        close()
        return MessagingException("IO Error", ioe)
    }

    override fun equals(other: Any?): Boolean {
        if (other is ImapFolder) {
            return other.serverId == serverId
        }
        return super.equals(other)
    }

    override fun hashCode(): Int {
        return serverId.hashCode()
    }

    private val logId: String
        get() {
            val folderId = "folder" + System.identityHashCode(this)
            return connection?.logId?.let { "$folderId/$it" } ?: folderId
        }

    /**
     * Search the remote ImapFolder.
     */
    @Throws(MessagingException::class)
    override fun search(
        queryString: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String> = search(queryString, requiredFlags, forbiddenFlags, performFullTextSearch, strict = false)

    override fun searchStrict(queryString: String, performFullTextSearch: Boolean): List<String> =
        search(queryString, null, null, performFullTextSearch, strict = true)

    private fun search(
        queryString: String?, requiredFlags: Set<Flag>?, forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean, strict: Boolean,
    ): List<String> {
        try {
            checkOpen()

            inSearch = true

            val searchCommand = MailBackend.searchMailbox(queryString, performFullTextSearch, requiredFlags, forbiddenFlags)

            try {
                val imapResponses = executeSimpleCommand(searchCommand)
                return (if (strict) SearchResponse.parseStrict(imapResponses) else SearchResponse.parse(imapResponses)).newest()
            } catch (ioe: IOException) {
                throw ioExceptionHandler(connection, ioe)
            }
        } finally {
            inSearch = false
        }
    }

    companion object {

        const val INBOX = "INBOX"

        private val RFC3501_DATE: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat {
                return SimpleDateFormat("dd-MMM-yyyy", Locale.US)
            }
        }
    }
}

private fun ImapConnection?.hasCapability(capability: String): Boolean {
    return this?.hasCapability(capability) == true
}

enum class OpenMode {
    READ_WRITE,
    READ_ONLY,
}
