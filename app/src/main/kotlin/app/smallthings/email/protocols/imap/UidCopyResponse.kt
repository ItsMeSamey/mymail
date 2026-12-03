package app.smallthings.email.legacy.mail.store.imap

internal object UidCopyResponse {
    fun parse(imapResponses: List<ImapResponse>, allowUntaggedResponse: Boolean = false): ImapMoveReceipt? {
        val uidMapping = mutableMapOf<String, String>()
        var uidValidity: Long? = null
        for (imapResponse in imapResponses) {
            val generation = parseUidCopyResponse(imapResponse, allowUntaggedResponse, uidMapping) ?: continue
            if (uidValidity != null && uidValidity != generation) throw app.smallthings.email.core.common.exception.MessagingException("Inconsistent COPYUID generation")
            uidValidity = generation
        }

        return if (uidValidity != null) {
            ImapMoveReceipt(uidValidity, uidMapping)
        } else {
            null
        }
    }

    @Suppress("ReturnCount", "ComplexCondition", "MagicNumber")
    private fun parseUidCopyResponse(
        response: ImapResponse,
        allowUntaggedResponse: Boolean,
        uidMappingOutput: MutableMap<String, String>,
    ): Long? {
        if (!(allowUntaggedResponse || response.isTagged) ||
            response.size < 2 ||
            !ImapResponseParser.equalsIgnoreCase(response[0], Responses.OK) ||
            !response.isList(1)
        ) {
            return null
        }

        val responseTextList = response.getList(1)
        if (responseTextList.size < 4 ||
            !ImapResponseParser.equalsIgnoreCase(responseTextList[0], Responses.COPYUID) ||
            !responseTextList.isString(1) ||
            !responseTextList.isString(2) ||
            !responseTextList.isString(3)
        ) {
            return null
        }

        val generation = responseTextList.getString(1).toLongOrNull()?.takeIf { it > 0 }
            ?: return null
        val sourceUids = ImapUtility.getImapSequenceValues(responseTextList.getString(2))
        val destinationUids = ImapUtility.getImapSequenceValues(responseTextList.getString(3))

        val size = sourceUids.size
        if (size == 0 || size != destinationUids.size) {
            return null
        }

        for (i in 0 until size) {
            val sourceUid = sourceUids[i]
            val destinationUid = destinationUids[i]
            uidMappingOutput[sourceUid] = destinationUid
        }
        return generation
    }
}
