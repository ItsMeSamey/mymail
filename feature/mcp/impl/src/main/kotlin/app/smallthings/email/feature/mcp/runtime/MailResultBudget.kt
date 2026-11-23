package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire

/** Leaves room for the coordinator's durable operation/status wrapper, without duplicating mail text. */
internal class MailResultBudget(private val payloadBytes: Int = 10 * 1024) {
    init { require(payloadBytes in 256..10 * 1024) }

    fun fits(payload: Map<String, Any?>): Boolean {
        if (McpJson.encode(payload).toByteArray(Charsets.UTF_8).size > payloadBytes) return false
        val wrapped = mapOf(
            "operation_id" to "o".repeat(128),
            "request_id" to "r".repeat(128),
            "status" to "succeeded",
            "result" to payload,
        )
        return try {
            // Every character of this otherwise valid 128-byte JSON-RPC id needs six escaped bytes.
            McpWire.response("\u0000".repeat(128), McpWire.toolResult("Email operation completed.", wrapped))
            true
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun requireFits(payload: Map<String, Any?>): Map<String, Any?> {
        if (!fits(payload)) throw MailBackendException("result_too_large")
        return payload
    }
}

/** Pure result pagination. A nonempty page always advances its cursor. */
internal class MailReadPager(private val budget: MailResultBudget) {
    fun <T> indexed(
        records: List<T>,
        offset: Int,
        limit: Int,
        value: (T) -> Map<String, Any?>,
        payload: (List<Map<String, Any?>>, Int?) -> Map<String, Any?>,
    ): Map<String, Any?> {
        if (offset < 0 || limit !in 1..25) throw MailBackendException("invalid_page")
        val selected = mutableListOf<Map<String, Any?>>()
        val end = minOf(records.size.toLong(), offset.toLong() + limit).toInt()
        var cursor = offset
        while (cursor < end) {
            val candidate = selected + value(records[cursor])
            val next = (cursor + 1).takeIf { it < records.size }
            if (!budget.fits(payload(candidate, next))) {
                if (selected.isEmpty()) throw MailBackendException("result_too_large")
                break
            }
            selected += candidate.last()
            cursor++
        }
        return budget.requireFits(payload(selected, cursor.takeIf { it < records.size }))
    }

    fun <T> body(
        text: String,
        bodyOffset: Int,
        nextBodyOffset: Int?,
        attachments: List<T>,
        attachmentOffset: Int,
        attachmentLimit: Int,
        attachment: (T, Int) -> Map<String, Any?>,
        payload: (String, Int?, List<Map<String, Any?>>, Int?) -> Map<String, Any?>,
    ): Map<String, Any?> {
        if (bodyOffset < 0 || attachmentOffset < 0 || attachmentLimit !in 1..25) {
            throw MailBackendException("invalid_page")
        }
        validUnicode(text)
        val points = text.codePointCount(0, text.length)
        val endOffset = bodyOffset.toLong() + points
        if (endOffset > Int.MAX_VALUE || (nextBodyOffset != null && nextBodyOffset.toLong() != endOffset) ||
            (points == 0 && nextBodyOffset != null)
        ) throw MailBackendException("invalid_backend_page")
        fun prefix(count: Int): String = text.substring(0, text.offsetByCodePoints(0, count))
        fun bodyNext(count: Int): Int? = if (count < points) bodyOffset + count else nextBodyOffset
        val minimum = if (points == 0) 0 else 1
        val selected = mutableListOf<Map<String, Any?>>()
        var attachmentCursor = attachmentOffset
        val attachmentEnd = minOf(attachments.size.toLong(), attachmentOffset.toLong() + attachmentLimit).toInt()
        while (attachmentCursor < attachmentEnd) {
            val candidate = selected + attachment(attachments[attachmentCursor], attachmentCursor)
            val next = (attachmentCursor + 1).takeIf { it < attachments.size }
            if (!budget.fits(payload(prefix(minimum), bodyNext(minimum), candidate, next)) &&
                !budget.fits(payload(text, nextBodyOffset, candidate, next))
            ) {
                if (selected.isEmpty()) throw MailBackendException("result_too_large")
                break
            }
            selected += candidate.last()
            attachmentCursor++
        }
        val nextAttachment = attachmentCursor.takeIf { it < attachments.size }
        // The final null cursor can make the complete body smaller than a truncated page.
        val whole = payload(text, nextBodyOffset, selected, nextAttachment)
        if (budget.fits(whole)) return whole
        // All remaining candidates have a non-null cursor and grow monotonically after escaping.
        var low = minimum
        var high = points - 1
        if (!budget.fits(payload(prefix(low), bodyNext(low), selected, nextAttachment))) {
            throw MailBackendException("result_too_large")
        }
        while (low < high) {
            val middle = low + (high - low + 1) / 2
            if (budget.fits(payload(prefix(middle), bodyNext(middle), selected, nextAttachment))) low = middle else high = middle - 1
        }
        return budget.requireFits(payload(prefix(low), bodyNext(low), selected, nextAttachment))
    }

    private fun validUnicode(text: String) {
        var index = 0
        while (index < text.length) {
            val char = text[index++]
            if (char.isHighSurrogate()) {
                if (index >= text.length || !text[index++].isLowSurrogate()) throw MailBackendException("invalid_mail_content")
            } else if (char.isLowSurrogate()) {
                throw MailBackendException("invalid_mail_content")
            }
        }
    }
}
