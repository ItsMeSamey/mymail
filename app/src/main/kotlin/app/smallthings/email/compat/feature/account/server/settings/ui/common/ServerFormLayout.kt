package app.smallthings.email.compat.feature.account.server.settings.ui.common

/** Keep field visibility and focus traversal together across setup and account edits. */
internal object ServerFormLayout {
    enum class Choice { Hidden, ReadOnly, Editable }

    data class Rows(
        val username: Boolean,
        val password: Boolean,
        val certificate: Boolean,
        val protocol: Boolean = false,
        val pop3Hint: Boolean = false,
        val namespaceAndCompression: Boolean = false,
        val imapPrefix: Boolean = false,
        val sendClientInfo: Boolean = false,
        val clientProfile: Boolean = false,
        val customNameAndVersion: Boolean = false,
        val customOAuthFields: Boolean = false,
    )

    fun outgoing(usernameRequired: Boolean, passwordRequired: Boolean, secure: Boolean, certificateAuth: Boolean) =
        Rows(usernameRequired, passwordRequired, secure || certificateAuth)

    fun incoming(
        connection: Boolean,
        creating: Boolean,
        imap: Boolean,
        autoNamespace: Boolean,
        sendClientInfo: Boolean,
        customProfile: Boolean,
        oauth: Boolean,
        passwordRequired: Boolean,
        secure: Boolean,
        certificateAuth: Boolean,
    ): Rows {
        val profile = !imap || sendClientInfo
        return Rows(
            username = connection,
            password = connection && passwordRequired,
            certificate = connection && (secure || certificateAuth),
            protocol = connection && creating,
            pop3Hint = connection && creating && !imap,
            namespaceAndCompression = connection && imap,
            imapPrefix = connection && imap && !autoNamespace,
            sendClientInfo = imap,
            clientProfile = profile,
            customNameAndVersion = profile && customProfile,
            customOAuthFields = profile && customProfile && oauth,
        )
    }

    const val STANDALONE = 0
    const val EDITOR = 1
    const val OPTION = 2

    // Group before hiding controls so a focused editor never needs reparenting.
    fun groupRows(rows: IntArray, identityOnly: Boolean) {
        var previous = STANDALONE
        var group = 0
        for (index in rows.indices) {
            val kind = if (identityOnly) EDITOR else rows[index]
            if (kind != STANDALONE && kind != previous) group++
            rows[index] = if (kind == STANDALONE) 0 else group
            previous = kind
        }
    }

    // Replace eligibility flags with next indices, Done (-1) or skipped (-2).
    fun keyboardOrder(rows: IntArray, lostFocus: Int): Int {
        var next = -1
        var last = -1
        var replacement = -1
        for (index in rows.indices.reversed()) {
            if (rows[index] == 0) {
                rows[index] = -2
                continue
            }
            rows[index] = next
            next = index
            if (last == -1) last = index
            if (index > lostFocus) replacement = index
        }
        return when {
            lostFocus < 0 -> -1
            replacement >= 0 -> replacement
            else -> last
        }
    }
}
