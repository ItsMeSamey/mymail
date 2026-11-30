package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.store.imap.ImapResponseParser.equalsIgnoreCase

internal class NamespaceResponse private constructor(val prefix: String, val hierarchyDelimiter: String) {
    companion object {
        @JvmStatic
        fun parse(responses: List<ImapResponse>): NamespaceResponse? = responses.firstNotNullOfOrNull { parse(it) }

        @JvmStatic
        fun parse(response: ImapResponse): NamespaceResponse? {
            if (response.size < 4 || !equalsIgnoreCase(response[0], Responses.NAMESPACE) ||
                !response.isList(1)
            ) {
                return null
            }

            val personalNamespaces = response.getList(1)
            if (!personalNamespaces.isList(0)) return null
            val first = personalNamespaces.getList(0)
            if (!first.isString(0) || !first.isString(1)) return null
            return NamespaceResponse(first.getString(0), first.getString(1))
        }
    }
}
