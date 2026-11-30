package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.store.imap.ImapResponseParser.equalsIgnoreCase
import java.util.Collections
import java.util.Locale

internal class CapabilityResponse private constructor(val capabilities: Set<String>) {
    companion object {
        @JvmStatic
        fun parse(responses: List<ImapResponse>): CapabilityResponse? {
            for (response in responses) {
                val result = when {
                    response.isNotEmpty() && equalsIgnoreCase(response[0], Responses.OK) &&
                        response.isList(1) -> parse(response.getList(1))
                    response.tag == null -> parse(response)
                    else -> null
                }
                if (result != null) return result
            }
            return null
        }

        @JvmStatic
        fun parse(capabilityList: ImapList): CapabilityResponse? {
            if (capabilityList.isEmpty() ||
                !equalsIgnoreCase(capabilityList[0], Responses.CAPABILITY)
            ) {
                return null
            }

            val capabilities = HashSet<String>(capabilityList.size - 1)
            for (index in 1 until capabilityList.size) {
                if (!capabilityList.isString(index)) return null
                capabilities.add(capabilityList.getString(index).uppercase(Locale.US))
            }
            return CapabilityResponse(Collections.unmodifiableSet(capabilities))
        }
    }
}
