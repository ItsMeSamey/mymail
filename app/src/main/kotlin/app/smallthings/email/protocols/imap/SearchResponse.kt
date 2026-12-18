package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan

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
