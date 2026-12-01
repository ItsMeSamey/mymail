package app.smallthings.email.legacy.ui.messageview

import androidx.core.text.HtmlCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.mail.internet.MimeMessage
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagePrinterTest : RobolectricTest() {
    @Test
    fun printDocumentInstallsImagePolicyBeforeBodyUnlessReaderAdmittedRemoteImages() {
        val printer = MessagePrinter(ApplicationProvider.getApplicationContext(), "Email", "No subject")
        val body = "<p>Printed content</p>"
        val blocked = printer.buildFullHtml("", body, allowRemoteImages = false)
        val allowed = printer.buildFullHtml("", body, allowRemoteImages = true)
        val policy = "img-src cid: data:"
        assertTrue(blocked.indexOf(policy) in 0 until blocked.indexOf("<body>"))
        assertTrue(!allowed.contains(policy))
        assertTrue(blocked.contains(body) && allowed.contains(body))
    }

    @Test
    fun printedHeadersKeepLiteralNamesAndSubjects() {
        val message = MimeMessage().apply {
            setSubject("Plan &amp; <Phase>")
            setHeader("From", "\"Team <North>\" <north@example.invalid>")
            setHeader("To", "\"Sales &amp; Support\" <sales@example.invalid>")
        }
        val printer = MessagePrinter(ApplicationProvider.getApplicationContext(), "Email", "No subject")
        val printed = HtmlCompat.fromHtml(printer.buildHeaderHtml(message), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

        assertTrue(printed.contains("Plan &amp; <Phase>"))
        assertTrue(printed.contains("Team <North> <north@example.invalid>"))
        assertTrue(printed.contains("Sales &amp; Support <sales@example.invalid>"))
    }
}
