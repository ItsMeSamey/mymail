package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.ClientCertificateError.CertificateExpired
import app.smallthings.email.legacy.mail.ClientCertificateError.RetrievalFailure
import app.smallthings.email.legacy.mail.ClientCertificateException
import app.smallthings.email.legacy.mail.MissingCapabilityException
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult.ClientCertificateError
import app.smallthings.email.legacy.mail.server.ServerSettingsValidator
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.IOException

class ImapServerSettingsValidator(
    private val trustedSocketFactory: TrustedSocketFactory,
    private val oAuth2TokenProviderFactory: OAuth2TokenProviderFactory?,
    private val clientInfoAppName: String,
    private val clientInfoAppVersion: String,
) : ServerSettingsValidator {

    @Suppress("TooGenericExceptionCaught")
    override fun checkServerSettings(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): ServerSettingsValidationResult {
        val config = object : ImapStoreConfig {
            override val logLabel = "check"
            override fun isSubscribedFoldersOnly() = false
            override fun isExpungeImmediately() = false
            override fun clientInfo() = ImapClientInfo(appName = clientInfoAppName, appVersion = clientInfoAppVersion)
        }
        val oAuth2TokenProvider = createOAuth2TokenProviderOrNull(authStateStorage)
        val store = RealImapStore(serverSettings, config, trustedSocketFactory, oAuth2TokenProvider)

        return try {
            store.checkSettings()

            ServerSettingsValidationResult.Success
        } catch (e: AuthenticationFailedException) {
            ServerSettingsValidationResult.AuthenticationError(e.messageFromServer)
        } catch (e: CertificateValidationException) {
            ServerSettingsValidationResult.CertificateError(e.certificateChain)
        } catch (e: NegativeImapResponseException) {
            ServerSettingsValidationResult.ServerError(e.responseText)
        } catch (e: MissingCapabilityException) {
            ServerSettingsValidationResult.MissingServerCapabilityError(e.capabilityName)
        } catch (e: ClientCertificateException) {
            when (e.error) {
                RetrievalFailure -> ClientCertificateError.ClientCertificateRetrievalFailure
                CertificateExpired -> ClientCertificateError.ClientCertificateExpired
            }
        } catch (e: MessagingException) {
            val cause = e.cause
            if (cause is IOException) {
                ServerSettingsValidationResult.NetworkError(cause)
            } else {
                ServerSettingsValidationResult.UnknownError(e)
            }
        } catch (e: IOException) {
            ServerSettingsValidationResult.NetworkError(e)
        } catch (e: Exception) {
            ServerSettingsValidationResult.UnknownError(e)
        }
    }

    private fun createOAuth2TokenProviderOrNull(authStateStorage: AuthStateStorage?): OAuth2TokenProvider? {
        return authStateStorage?.let {
            oAuth2TokenProviderFactory?.create(it)
        }
    }
}

/** The wire reader fills one flat payload per SEARCH line. Only legacy
 * lookups accept a numeric prefix; definitive lookups reject any bad field. */
internal class SearchResponse : java.io.Serializable {
    private var values = LongArray(0)
    private var size = 0
    private var canonical = true
    private var stopped = false
    var atomCount = 0
        private set
    val numbers: List<Long> get() = values.asList().subList(0, size)

    private fun reserve(count: Int) {
        val required = Math.addExact(size, count)
        if (required > values.size) values = values.copyOf(maxOf(required, 4, values.size + values.size / 2))
    }

    // The receipt owns the count followed immediately by that many UIDs.
    fun appendBatch(batch: LongArray, receipt: Int) {
        val count = batch[receipt].toInt()
        val offset = receipt + 1
        atomCount = Math.addExact(atomCount, count)
        if (stopped) return
        reserve(count)
        batch.copyInto(values, size, offset, offset + count)
        size += count
    }

    fun appendAtom(text: String?) {
        atomCount = Math.addExact(atomCount, 1)
        if (stopped) return
        val uid = text?.toLongOrNull()
        if (uid == null || uid !in 1..0xffffffffL || uid.toString() != text) canonical = false
        if (uid == null) {
            stopped = true
            return
        }
        reserve(1)
        values[size++] = uid
    }

    fun newest(): List<String> = FolderDownloadPlan.orderSearch(values, size)

    fun uniqueUid(): String? {
        val packet = longArrayOf(0L, 0L, 0L, descriptor(0), values.getOrNull(0) ?: 0L)
        val rows = if (size > 1) arrayOf<LongArray?>(values) else null
        MailBackend.projectSearch(UNIQUE, 0, 1, true, packet, rows)
        return if (packet[1] == 0L) null else packet[2].toString()
    }

    private fun descriptor(event: Int): Long =
        (size.toLong() shl 32) or 4L or (if (canonical) 8L else 0L) or event.toLong()

    companion object {
        private const val MERGE = 0
        private const val STRICT = 1
        private const val COUNT = 2
        private const val FIRST = 3
        private const val MAXIMUM = 4
        private const val UNIQUE = 5
        private const val PAGE = 32

        private class Result(width: Int) {
            val packet = LongArray(3 + width * 2)
            var source: SearchResponse? = null
            val scalar: Long? get() = if (packet[1] == 0L) null else packet[2]
        }

        fun countAtoms(responses: List<ImapResponse>): Int = project(responses, COUNT).packet[2].toInt()
        fun firstUid(responses: List<ImapResponse>): Long? = project(responses, FIRST).scalar
        fun highest(responses: List<ImapResponse>): Long? = project(responses, MAXIMUM).scalar

        @JvmStatic
        fun parse(responses: List<ImapResponse>): SearchResponse {
            val plan = project(responses, MERGE)
            val slot = plan.packet[1].toInt()
            if (slot > 0) return checkNotNull(plan.source)
            val joined = SearchResponse()
            if (slot == 0) return joined
            // Exactly one destination, including when a server splits a UID set
            // across many replies. Never borrow an input as the merge buffer.
            joined.values = LongArray(plan.packet[2].toInt())
            for (response in responses) {
                val line = response.getOrNull(1) as? SearchResponse ?: continue
                line.values.copyInto(joined.values, joined.size, 0, line.size)
                joined.size += line.size
            }
            return joined
        }

        fun parseStrict(responses: List<ImapResponse>): SearchResponse =
            checkNotNull(project(responses, STRICT).source)

        // Only the MAX projection needs whole numeric prefixes. No response
        // text, tags, account handles or mutable mail objects cross this ABI.
        private fun project(responses: List<ImapResponse>, mode: Int): Result {
            val width = responses.size.coerceIn(1, PAGE)
            val result = Result(width)
            val packet = result.packet
            var rows: Array<LongArray?>? = null
            val input = responses.iterator()
            var base = 0
            while (true) {
                var count = 0
                while (count < width && input.hasNext()) {
                    val response = input.next()
                    val line = response.getOrNull(1) as? SearchResponse
                    val event = when {
                        mode != STRICT -> 0
                        response.isTagged -> if (ImapResponseParser.equalsIgnoreCase(response.firstOrNull(), Responses.OK)) 1 else 2
                        !response.isContinuationRequested &&
                            ImapResponseParser.equalsIgnoreCase(response.firstOrNull(), Responses.SEARCH) -> 3
                        else -> 0
                    }
                    // Keep the inspected payload, not a second lookup through a mutable list.
                    if (event == 3 || (mode == MERGE && line != null)) result.source = line
                    packet[3 + 2 * count] = line?.descriptor(event) ?: event.toLong()
                    packet[4 + 2 * count] = when {
                        line == null -> 0L
                        mode == COUNT -> line.atomCount.toLong()
                        line.size == 0 -> 0L
                        else -> line.values[0]
                    }
                    if (mode == MAXIMUM && line != null && line.size > 1) {
                        if (rows == null) rows = arrayOfNulls<LongArray>(width)
                        rows[count] = line.values
                    }
                    count++
                }
                val last = !input.hasNext()
                MailBackend.projectSearch(mode, base, count, last, packet, rows)
                if (last) return result
                base += count
            }
        }
    }
}

internal object UidCopyResponse {
    fun parse(
        imapResponses: List<ImapResponse>,
        allowUntaggedResponse: Boolean = false,
        expectedSourceUids: Set<String>? = null,
    ): ImapMoveReceipt? {
        fun unusable() = if (expectedSourceUids == null) null else ImapMoveReceipt.unusable
        val codes = imapResponses.mapNotNull { row ->
            if ((!allowUntaggedResponse && !row.isTagged) || row.replyView() and 0x4000 == 0) return@mapNotNull null
            val code = row.getList(1)
            if (code.size != 4 || !code.isString(1) || !code.isString(2) || !code.isString(3)) return unusable()
            code
        }
        if (codes.isEmpty()) return null
        if (codes.size > Int.MAX_VALUE / 2 || (expectedSourceUids?.size ?: 0) > Int.MAX_VALUE - codes.size) return unusable()

        // Pass references, not expanded ranges. Preserve platform decimal
        // parsing for generation and noncanonical submitted keys.
        val facts = LongArray(codes.size + (expectedSourceUids?.size ?: 0))
        codes.forEachIndexed { i, code -> facts[i] = code.getString(1).toLongOrNull() ?: 0L }
        expectedSourceUids?.forEachIndexed { i, text ->
            val uid = text.toLongOrNull()?.takeIf { it > 0 } ?: return unusable()
            facts[codes.size + i] = if (uid.toString() == text) uid else -uid
        }
        val atoms = Array(codes.size * 2) { i -> codes[i / 2].getString(2 + i % 2) }
        val words = MailBackend.copyReceipt(atoms, facts, expectedSourceUids != null) ?: return unusable()
        val mapping = linkedMapOf<String, String>()
        for (i in 1 until words.size) {
            mapping[(words[i] ushr 32).toString()] = (words[i] and 0xffff_ffffL).toString()
        }
        return ImapMoveReceipt(words[0], mapping)
    }
}

internal fun interface UntaggedHandler {
    @Throws(IOException::class)
    fun handleAsyncUntaggedResponse(response: ImapResponse)
}
