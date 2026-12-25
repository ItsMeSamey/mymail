package app.smallthings.email.legacy.ui.messagelist.item

/** Each retained row owns its palette state. Widgets and previews use the same display rules. */
internal class InboxRow {
    companion object {
        const val READ = 1
        const val GROUPED = 1 shl 1
        const val SHOW_AVATAR = 1 shl 2
        const val SHOW_STAR = 1 shl 3
        const val SENDER_FIRST = 1 shl 4
        const val HAS_SUBJECT = 1 shl 5
        const val HAS_PREVIEW = 1 shl 6
        const val SELECTED = 1 shl 7
        const val ACTIVE = 1 shl 8
        const val STARRED = 1 shl 9
        const val ANSWERED = 1 shl 10
        const val FORWARDED = 1 shl 11
        const val ATTACHMENTS = 1 shl 12
        const val ACCOUNT_INDICATOR = 1 shl 13
        const val ENCRYPTED = 1 shl 14
        const val SELECTION_COLORS_COLLIDE = 1 shl 15

        // The first three bits select the surface, the next two the reply/forward icon.
        const val SELECTED_PRIMARY = 1
        const val SELECTED_SURFACE = 2
        const val ACTIVE_SURFACE = 3
        const val UNREAD_SURFACE = 4
        const val BOLD = 1 shl 5
        const val SELECT = 1 shl 6
        const val ACTIVATE = 1 shl 7
        const val FILLED_STAR = 1 shl 8
        const val AVATAR_ACTION = 1 shl 9
        const val STAR_ACTION = 1 shl 10
        const val SENDER_TITLE = 1 shl 11
        const val THREAD_COUNT = 1 shl 12
        const val APPEND_EXCERPT = 1 shl 13
        const val ATTACHMENT = 1 shl 14
        const val ACCOUNT = 1 shl 15
        const val NO_SUBJECT = 1 shl 16
        const val STRIP_SUBJECT = 1 shl 17
        const val ENCRYPTED_PREVIEW = 1 shl 18
    }

    private var current = 0L

    fun project(flags: Int, threads: Int, lines: Int): Long {
        fun has(flag: Int) = flags and flag != 0
        val grouped = has(GROUPED) && threads > 1
        var roles = when {
            has(SELECTED) -> if (has(SELECTION_COLORS_COLLIDE)) SELECTED_PRIMARY else SELECTED_SURFACE
            has(ACTIVE) -> ACTIVE_SURFACE
            !has(READ) -> UNREAD_SURFACE
            else -> 0
        }
        if (has(ANSWERED)) roles = roles or 8
        if (has(FORWARDED)) roles = roles or 16
        if (!has(READ)) roles = roles or BOLD
        if (has(SELECTED)) roles = roles or SELECT
        if (has(ACTIVE)) roles = roles or ACTIVATE
        if (has(STARRED)) roles = roles or FILLED_STAR
        if (has(SHOW_AVATAR)) roles = roles or AVATAR_ACTION
        if (has(SHOW_STAR)) roles = roles or STAR_ACTION
        if (has(SENDER_FIRST)) roles = roles or SENDER_TITLE
        if (grouped) roles = roles or THREAD_COUNT
        if (lines > 0 && has(HAS_PREVIEW or ENCRYPTED)) roles = roles or APPEND_EXCERPT
        if (has(ATTACHMENTS)) roles = roles or ATTACHMENT
        if (has(ACCOUNT_INDICATOR)) roles = roles or ACCOUNT
        if (!has(HAS_SUBJECT)) roles = roles or NO_SUBJECT
        else if (grouped) roles = roles or STRIP_SUBJECT
        if (has(ENCRYPTED)) roles = roles or ENCRYPTED_PREVIEW
        current = (lines.coerceAtLeast(1).toLong() shl 32) or roles.toLong()
        return current
    }

    fun refreshSelectionPalette(collides: Boolean): Long {
        if (current.hasRowRole(SELECT)) {
            val surface = if (collides) SELECTED_PRIMARY else SELECTED_SURFACE
            current = (current and 7L.inv()) or surface.toLong()
        }
        return current
    }
}
