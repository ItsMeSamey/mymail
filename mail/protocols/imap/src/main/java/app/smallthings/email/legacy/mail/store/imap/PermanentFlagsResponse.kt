package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.store.imap.ImapResponseParser.equalsIgnoreCase
import java.util.Collections
import java.util.Locale

internal class PermanentFlagsResponse private constructor(val flags: Set<Flag>, private val keywords: Boolean) {
    fun canCreateKeywords(): Boolean = keywords

    companion object {
        @JvmStatic
        fun parse(response: ImapResponse): PermanentFlagsResponse? {
            if (response.isTagged || !equalsIgnoreCase(response[0], Responses.OK) ||
                !response.isList(1)
            ) {
                return null
            }

            val code = response.getList(1)
            if (code.size < 2 || !equalsIgnoreCase(code[0], Responses.PERMANENTFLAGS) ||
                !code.isList(1)
            ) {
                return null
            }

            val list = code.getList(1)
            val flags = HashSet<Flag>(list.size)
            var keywords = false
            for (index in list.indices) {
                if (!list.isString(index)) return null
                when (list.getString(index).lowercase(Locale.US)) {
                    "\\deleted" -> flags.add(Flag.DELETED)
                    "\\answered" -> flags.add(Flag.ANSWERED)
                    "\\seen" -> flags.add(Flag.SEEN)
                    "\\flagged" -> flags.add(Flag.FLAGGED)
                    "\$forwarded" -> flags.add(Flag.FORWARDED)
                    "\\*" -> keywords = true
                }
            }
            return PermanentFlagsResponse(Collections.unmodifiableSet(flags), keywords)
        }
    }
}
