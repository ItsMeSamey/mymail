package app.smallthings.email.legacy.message.html

internal object UriLinkifier : TextToHtml.HtmlModifier {
    override fun findModifications(text: CharSequence): List<HtmlModification> =
        UriMatcher.findUris(text, ::LinkifyUri)

    private class LinkifyUri(startIndex: Int, endIndex: Int) : HtmlModification.Wrap(startIndex, endIndex) {
        override fun appendPrefix(textToHtml: TextToHtml) {
            textToHtml.appendHtml("<a href=\"")
            textToHtml.appendHtmlAttributeEncoded(startIndex, endIndex)
            textToHtml.appendHtml("\">")
        }

        override fun appendSuffix(textToHtml: TextToHtml) {
            textToHtml.appendHtml("</a>")
        }
    }
}
