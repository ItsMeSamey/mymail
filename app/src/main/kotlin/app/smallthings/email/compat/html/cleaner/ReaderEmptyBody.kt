package app.smallthings.email.compat.html.cleaner

/** Worker evidence about the selected MIME body when its WebView still has zero height. */
enum class ReaderEmptyBody {
    UNKNOWN, EMPTY_PLAIN, EMPTY_HTML, REMOTE_IMAGES_ONLY, VISIBLE_PLAIN_TEXT;

    companion object {
        @JvmStatic
        fun classify(decoded: String, plain: Boolean): ReaderEmptyBody =
            when (HtmlSanitizer.evidence(decoded, plain)) {
                1 -> EMPTY_PLAIN
                2 -> EMPTY_HTML
                3 -> REMOTE_IMAGES_ONLY
                else -> UNKNOWN
            }

        @JvmStatic
        fun classify(source: MessageHtmlSource): ReaderEmptyBody = classify(source.html, false)
    }
}
