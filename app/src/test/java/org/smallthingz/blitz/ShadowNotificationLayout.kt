package org.smallthingz.blitz

import android.content.Context
import android.graphics.Color
import org.jsoup.Jsoup
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowViewGroup

/** The host runs the real HTML parser and widgets; a typed document replaces Android-only JNI layout. */
@Implements(value = EmailHtmlView::class, isInAndroidSdk = false)
class ShadowNotificationLayout : ShadowViewGroup() {
    companion object {
        @JvmStatic @Implementation
        fun prepare(context: Context, html: String, width: Int, height: Int, dark: Boolean): EmailHtmlView.Document {
            MailDom.parse(html)
            val body = Jsoup.parse(html).body()
            val src = body.selectFirst("img")?.attr("src")
            val wire = MailRendererInteractionTest().projectedFixture(Color.BLACK, Color.WHITE, if (src == null) 0 else 1, body.text(), src.orEmpty())
            val constructor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            return constructor.apply { isAccessible = true }.newInstance(ViewTree.read(wire), width)
        }
    }
}
