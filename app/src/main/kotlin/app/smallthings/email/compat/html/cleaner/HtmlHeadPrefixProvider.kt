package app.smallthings.email.compat.html.cleaner

/** Optional app content inserted after sanitization only for explicitly admitted generated content. */
interface HtmlHeadPrefixProvider : HtmlHeadProvider {
    val headPrefixHtml: String
}
