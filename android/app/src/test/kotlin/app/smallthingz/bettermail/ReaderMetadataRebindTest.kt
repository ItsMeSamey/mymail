package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Real native reader, synthetic local documents only; no live Chromium, account or mail engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class ReaderMetadataRebindTest {
    @Test @Config(qualifiers = "w360dp-h640dp-night-mdpi")
    fun darkHtmlUsesPairedColorsWithoutChangingMessageOrLink() = checkHtml(true)

    @Test @Config(qualifiers = "w360dp-h640dp-notnight-mdpi")
    fun lightHtmlKeepsSenderColors() = checkHtml(false)

    private fun checkHtml(dark: Boolean) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner = controller.get()
            assertEquals(dark, owner.dark)
            val reader = MessageReader(owner)
            owner.setContentView(reader)
            val body = """<table><tr><td style="background-color:#ffffff;color:#000000;">
                <span style="background-color:#993311;color:#ff9999;">Accent</span>
                <img src="data:image/png;base64,iVBORw0KGgo=">
                <a href="https://fixture.invalid/open" style="display:inline-block;background-color:#ffffff;color:#000000;">
                <span style="color:#000000;font-weight:650;">Read</span></a></td></tr></table>"""
            val message = page("Header\n\nRead", "Message", "Sender", "Recipient", 1700000000000L)
                .put("rich", "<p>Header</p>$body")
            reader.display(message, PopupMenu(owner, reader).menu.add("Images"), null)
            var document: Any? = null
            for (attempt in 1..60) {
                layout(reader)
                document = field<Any?>(reader, "document")
                if (document != null) break
            }
            val source = checkNotNull(document)
            val stream = source.javaClass.getDeclaredMethod("open").apply { isAccessible = true }
                .invoke(source) as java.io.InputStream
            val html = stream.bufferedReader().use { it.readText() }
            assertEquals(body, html.substringAfter("<body>"))
            assertTrue(html.contains("default-src 'none'"))
            val css = html.substringBefore("</style>")
            assertEquals(dark, css.contains("@media screen"))
            if (dark) {
                fun color(value: Int) = "#%06x".format(value and 0xffffff)
                assertTrue(css.contains("background-color:transparent!important;color:inherit!important"))
                val palette = owner.palette
                val link = color(readerInk(palette.primary, palette.surface))
                val buttonInk = color(readerInk(palette.onPrimaryContainer, palette.primaryContainer))
                val prose = """body a[href]:not([style*="display:"])"""
                assertTrue(css.contains("$prose{background-color:transparent!important;color:$link!important;text-decoration:underline!important}"))
                // A blanket link override would break the authored button's paired colors.
                assertFalse(css.contains("body a[href]{"))
                assertTrue(css.contains("body a[href] span{color:inherit!important}"))
                assertTrue(css.contains("{color:#ff9999!important}"))
                assertFalse(css.contains("#993311") || css.contains("{color:#000000!important}"))
                assertFalse(css.contains("body th{"))
                val fallback = """body a[href][style*="display:"]:not([style*="background-color:"])"""
                assertTrue(css.contains("$fallback{background-color:${color(palette.primaryContainer)}!important;color:$buttonInk!important;text-decoration:none!important}"))
            }
            reader.destroy()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun darkAccentsRejectUnreadableColorsAndNeverExpandArbitraryTextIntoCss() {
        val paper = 0xff181818.toInt()
        val css = readerAccents("""<span style="color:#222244;">Low</span>
            <span style="color:#99ffaa;">Safe</span><span style="color:#abcdef}bogus;">Ignore</span>""", 0, paper)
        assertFalse(css.contains("#222244") || css.contains("#abcdef") || css.contains("bogus"))
        assertTrue(css.contains("#99ffaa"))
        val link = readerInk(0xff222244.toInt(), paper)
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(link, paper) >= 4.5)
    }

    @Test fun delayedCommitCannotRevealThePreviousMessage() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner = controller.get()
            val reader = MessageReader(owner)
            owner.setContentView(reader)
            val images = PopupMenu(owner, reader).menu.add("Images")
            fun show(name: String): String {
                val message = page("Header\n\n$name", name, "Sender", "Recipient", 1700000000000L)
                    .put("rich", "<p>Header</p><div>$name</div>")
                reader.display(message, images, null)
                repeat(60) {
                    layout(reader)
                    val document = field<Any?>(reader, "document")
                    if (document != null) return field(document, "url")
                }
                error("Reader did not prepare $name")
            }
            val first = show("First")
            val web = reader.getChildAt(0) as WebView
            web.webViewClient.onPageCommitVisible(web, first)
            assertEquals(1f, web.alpha, 0f)
            val second = show("Second")
            assertNotEquals(first, second)
            web.webViewClient.onPageCommitVisible(web, first)
            web.webViewClient.onPageFinished(web, first)
            assertNull(field<Any?>(reader, "committedDocument"))
            assertEquals(0f, web.alpha, 0f)
            web.webViewClient.onPageCommitVisible(web, second)
            assertSame(field<Any>(reader, "document"), field<Any?>(reader, "committedDocument"))
            assertEquals(1f, web.alpha, 0f)
            reader.destroy()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun retainedBodyDoesNotFreezeChangedHeaderOrResetScroll() {
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val getScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply { isAccessible = true }
        val oldScale = getScale.invoke(null) as Float
        setScale.invoke(null, 0f)
        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
            try {
                assertFalse(MailEngine.available)
                val owner = controller.get()
                assertTrue(owner.model.accounts.value.isEmpty())
                settle()
                val reader = MessageReader(owner)
                owner.setContentView(reader)
                val menu = PopupMenu(owner, reader).menu
                val body = "Header\n\n" + (1..140).joinToString("\n") { "Synthetic line $it" }
                val first = page(body,"First","Sender A","Recipient A",1700000000000L)
                reader.display(first, menu.add("Images"), null)
                layout(reader)
                val text = field<TextView>(reader,"text")
                val subject = field<TextView>(reader,"subject")
                val recipient = field<TextView>(reader,"recipient")
                val date = field<TextView>(reader,"date")
                val metadata = field<View>(reader,"metadata")
                val plain = field<ScrollView>(reader,"plain")
                assertTrue(text.isAttachedToWindow && plain.isShown)
                assertEquals("First", subject.text.toString())
                assertEquals("Sender A", reader.senderHeading.sender.text.toString())
                assertEquals("To Recipient A", recipient.text.toString())
                assertEquals(Gravity.START, recipient.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
                assertEquals(metadata.paddingLeft, recipient.left)
                assertEquals(reader.width - owner.dp(16), metadata.left + date.right)
                assertTrue(recipient.right < date.left)
                val beforeDate = date.text.toString()
                assertTrue(beforeDate.isNotEmpty())
                val beforeBody = text.text
                assertTrue(beforeBody.startsWith("Synthetic line 1"))
                plain.scrollTo(0, 170)
                val offset = plain.scrollY
                assertTrue("actual native scroll must be nonzero", offset > 0)
                var bodyChanges = 0
                var subjectChanges = 0
                var recipientChanges = 0
                watch(text) { bodyChanges++ }
                watch(subject) { subjectChanges++ }
                watch(recipient) { recipientChanges++ }
                subject.maxLines = Int.MAX_VALUE
                val replacement = page(body,"Second","Sender B","Recipient B",1710000000000L)
                assertSame(first.opt("body"), replacement.opt("body"))
                reader.display(replacement, menu.add("Images again"), null)
                layout(reader)
                assertEquals("retained body must not freeze subject", "Second", subject.text.toString())
                assertEquals("Sender B", reader.senderHeading.sender.text.toString())
                assertEquals("Sender B, senderb@fixture.invalid", reader.senderHeading.contentDescription.toString())
                assertEquals("To Recipient B", recipient.text.toString())
                assertNotEquals(beforeDate, date.text.toString())
                assertEquals("To Recipient B, ${date.text}, Message details", metadata.contentDescription.toString())
                assertSame(beforeBody, text.text)
                assertEquals(offset, plain.scrollY)
                assertEquals(Int.MAX_VALUE, subject.maxLines)
                assertEquals(0, bodyChanges)
                assertEquals(1, subjectChanges)
                assertEquals(1, recipientChanges)
                // Repeated render and value-identical replacement retain all native widgets and body.
                reader.display(replacement, menu.add("Images repeat"), null)
                reader.display(page(body,"Second","Sender B","Recipient B",1710000000000L), menu.add("Images same"), null)
                layout(reader)
                assertEquals(offset, plain.scrollY)
                assertEquals(0, bodyChanges)
                assertEquals(1, subjectChanges)
                assertEquals(1, recipientChanges)
                assertSame(beforeBody, text.text)
                val newBody = "Header\n\nDifferent document content"
                reader.display(page(newBody,"Second","Sender B","Recipient B",1710000000000L), menu.add("Images next document"), null)
                layout(reader)
                assertEquals(3, subject.maxLines)
                assertEquals("Different document content", text.text.toString())
                assertEquals(0, plain.scrollY)
                assertEquals(1, subjectChanges)
                assertEquals(1, recipientChanges)
                reader.destroy()
            } finally { controller.pause().stop().destroy() }
        } finally { setScale.invoke(null, oldScale) }
    }
    private fun page(body:String, subject:String, sender:String, recipient:String, date:Long): JSONObject {
        fun person(name:String) = JSONObject().put("name",name).put("address",name.lowercase().replace(" ","")+"@fixture.invalid")
        return JSONObject().put("body",body).put("folder",0).put("selected",0)
            .put("original",JSONObject().put("id",1).put("size",100))
            .put("headers", JSONObject().put("from", JSONArray().put(person(sender))).put("to",JSONArray().put(person(recipient))))
            .put("rows",JSONArray().put(JSONObject().put("key","same-fixture").put("subject",subject).put("date",date)))
    }
    private fun layout(view:View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY))
        view.layout(0,0,360,480)
        settle()
    }
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner:Any,name:String):T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(owner) as T
    private fun watch(text: TextView, changed: ()->Unit) = text.addTextChangedListener(object:TextWatcher {
        override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
        override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { changed() }
        override fun afterTextChanged(s:Editable?) {}
    })
}
