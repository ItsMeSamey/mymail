package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.store.imap.ImapResponseParser.equalsIgnoreCase

internal class SelectOrExamineResponse private constructor(private val mode: OpenMode?) {
    fun hasOpenMode(): Boolean = mode != null

    val openMode: OpenMode
        get() = checkNotNull(mode) { "Called getOpenMode() despite hasOpenMode() returning false" }

    companion object {
        @JvmStatic
        fun parse(response: ImapResponse): SelectOrExamineResponse? {
            if (!response.isTagged || !equalsIgnoreCase(response[0], Responses.OK)) return null
            if (!response.isList(1)) return SelectOrExamineResponse(null)

            val code = response.getList(1)
            if (!code.isString(0)) return SelectOrExamineResponse(null)
            val name = code.getString(0)
            val mode = when {
                name.equals("READ-ONLY", ignoreCase = true) -> OpenMode.READ_ONLY
                name.equals("READ-WRITE", ignoreCase = true) -> OpenMode.READ_WRITE
                else -> null
            }
            return SelectOrExamineResponse(mode)
        }
    }
}
