package app.smallthings.email.legacy.message.signature

import app.smallthings.email.legacy.message.html.HtmlConverter

class HtmlSignatureRemover {
    companion object {
        @JvmStatic
        fun stripSignature(content: String): String = HtmlConverter.stripSignature(content)
    }
}
