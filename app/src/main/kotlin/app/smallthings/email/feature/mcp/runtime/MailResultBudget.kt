package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.backend.MailAttachment
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.backend.MailTextPages
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire

/** Leaves room for the coordinator's durable operation/status wrapper, without duplicating mail text. */
internal class MailResultBudget(private val payloadBytes: Int = 10 * 1024) {
    init { require(payloadBytes in 256..10 * 1024) }

    fun fits(payload: Map<String, Any?>) = remaining(payload, measureWire = false) >= 0

    /** Bytes for escaped text and its numeric cursor. The probe already includes "" and one digit. */
    fun prefixRoom(probe: Map<String, Any?>) = remaining(probe, measureWire = true) + 1

    private fun remaining(payload: Map<String, Any?>, measureWire: Boolean): Int {
        val room = payloadBytes - McpJson.encode(payload).toByteArray(Charsets.UTF_8).size
        if (room < 0) return -1
        val wrapped = mapOf(
            "operation_id" to "o".repeat(128),
            "request_id" to "r".repeat(128),
            "status" to "succeeded",
            "result" to payload,
        )
        return try {
            // Every character of this otherwise valid 128-byte JSON-RPC id needs six escaped bytes.
            val wire = McpWire.response("\u0000".repeat(128), McpWire.toolResult("Email operation completed.", wrapped))
            if (measureWire) minOf(room, McpJson.RESPONSE_BYTES - wire.toByteArray(Charsets.UTF_8).size) else room
        } catch (_: IllegalArgumentException) {
            -1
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

    fun body(
        text: String,
        bodyOffset: Int,
        nextBodyOffset: Int?,
        attachments: List<MailAttachment>,
        attachmentOffset: Int,
        attachmentLimit: Int,
        fixed: Map<String, Any?>,
    ): Map<String, Any?> {
        if (bodyOffset < 0 || attachmentOffset < 0 || attachmentLimit !in 1..25) {
            throw MailBackendException("invalid_page")
        }
        try {
            McpJson.validUnicode(text)
        } catch (_: IllegalArgumentException) {
            throw MailBackendException("invalid_mail_content")
        }
        val points = text.codePointCount(0, text.length)
        val endOffset = bodyOffset.toLong() + points
        if (endOffset > Int.MAX_VALUE || (nextBodyOffset != null && nextBodyOffset.toLong() != endOffset) ||
            (points == 0 && nextBodyOffset != null)
        ) throw MailBackendException("invalid_backend_page")
        fun payload(body: String, next: Int?, rows: List<Map<String, Any?>>, cursor: Int?) =
            fixed + mapOf("body" to body, "next_body_offset" to next,
                "attachments" to rows, "next_attachment_offset" to cursor)
        val minimum = if (points <= 1 || attachmentOffset >= attachments.size) text
            else text.substring(0, text.offsetByCodePoints(0, 1))
        val minimumNext = if (points <= 1) nextBodyOffset else bodyOffset + 1
        val selected = mutableListOf<Map<String, Any?>>()
        var attachmentCursor = attachmentOffset
        val attachmentEnd = minOf(attachments.size.toLong(), attachmentOffset.toLong() + attachmentLimit).toInt()
        while (attachmentCursor < attachmentEnd) {
            val candidate = selected + MailResultJson.attachment(attachments[attachmentCursor], attachmentCursor)
            val next = (attachmentCursor + 1).takeIf { it < attachments.size }
            if (!budget.fits(payload(minimum, minimumNext, candidate, next)) &&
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
        if (points < 2) throw MailBackendException("result_too_large")
        val room = budget.prefixRoom(payload("", 0, selected, nextAttachment))
        if (room < 2) throw MailBackendException("result_too_large")
        val page = MailTextPages.jsonPrefix(text, bodyOffset, room)
        return budget.requireFits(payload(page.text, page.nextOffset, selected, nextAttachment))
    }
}
