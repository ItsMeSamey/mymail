package app.smallthingz.bettermail

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MailDiscoveryTest {
    @Test fun domainsUseExactAliasesAndSupportedServers() {
        assertEquals(MailSetup("google", "imap.gmail.com", "smtp.gmail.com"), discoverMail(" GoOgLeMail.COM. "))
        for (alias in listOf("outlook.com", "hotmail.co.uk", "live.com.au", "msn.com")) {
            assertEquals(MailSetup("microsoft", "outlook.office365.com", "smtp.office365.com"), discoverMail(alias))
        }
        assertEquals(MailSetup("imap", "imap.mail.yahoo.com", "smtp.mail.yahoo.com"), discoverMail("ymail.com"))
        assertEquals(discoverMail("yahoo.com"), discoverMail("yahoo.co.uk"))
        assertEquals(MailSetup("imap", "imap.fastmail.com", "smtp.fastmail.com"), discoverMail("fastmail.fm"))
        assertEquals(MailSetup("imap", "imap.aol.com", "smtp.aol.com"), discoverMail("aol.com"))
        assertEquals(MailSetup("imap", "imap.zoho.com", "smtp.zoho.com"), discoverMail("zohomail.com"))
        assertEquals(MailSetup("imap", "imap.mail.me.com"), discoverMail("mac.com"))
        assertEquals(MailSetup("imap", "imap.gmx.net"), discoverMail("gmx.de"))
        assertEquals(MailSetup("imap", "imap.gmx.com"), discoverMail("gmx.us"))
        assertEquals(MailSetup("imap", "imap.web.de"), discoverMail("web.de"))
        assertEquals(MailSetup("imap", "imap.mail.com"), discoverMail("mail.com"))
    }

    @Test fun unknownDomainsAndAddressesStayManual() {
        for (name in listOf("", "example.org", "a@gmail.com", "gmail.com..", "gmail.com.example",
            "live.example.org", "yahoo.example.org", "https://gmail.com", "myhotmail.com")) {
            assertNull(name, discoverMail(name))
        }
    }

    private val domain = "example.org"

    @Test fun mxWireQuestionUsesExactDnsHeaderAndCanonicalName() {
        val query = checkNotNull(mailMxQuery(" ExAmPlE.Org. ", 0x5566))
        val expected = byteArrayOf(
            0x55, 0x66, 0x01, 0, 0, 1, 0, 0, 0, 0, 0, 0,
            7, 101, 120, 97, 109, 112, 108, 101,
            3, 111, 114, 103, 0, 0, 15, 0, 1
        )
        org.junit.Assert.assertArrayEquals(expected, query)
        val max = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".")
        assertEquals(253, max.length)
        assertEquals(271, checkNotNull(mailMxQuery(max, 65535)).size)
        for (bad in listOf("a".repeat(64) + ".org", "a..org", "x.org..", "x@org.com", "x.123")) {
            assertNull(mailMxQuery(bad, 0))
        }
    }

    @Test fun mxResponseWithWrongQuestionClassTypeOrRcodeStaysManual() {
        val valid = response("smtp.google.com")
        val questionTail = checkNotNull(mailMxQuery(domain, 1)).size - 4
        assertNull(mailFromMx(domain, valid.copyOf().also { it[questionTail + 1] = 1 }))
        assertNull(mailFromMx(domain, valid.copyOf().also { it[questionTail + 3] = 3 }))
        assertNull(mailFromMx(domain, valid.copyOf().also { it[3] = 0x83.toByte() }))
        assertNull(mailFromMx(domain, response()))
    }

    private fun response(vararg hosts: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        with(DataOutputStream(bytes)) {
            fun name(value: String) {
                for (part in value.split('.')) {
                    writeByte(part.length)
                    writeBytes(part)
                }
                writeByte(0)
            }
            writeShort(1)
            writeShort(0x8180)
            writeShort(1)
            writeShort(hosts.size)
            writeInt(0)
            name(domain)
            writeShort(15)
            writeShort(1)
            val firstHost = size() + 14
            for (host in hosts) {
                writeShort(0xc00c)
                writeShort(15)
                writeShort(1)
                writeInt(60)
                writeShort(if (host == "alt1.*") 9 else host.length + 4)
                writeShort(10)
                if (host == "alt1.*") {
                    writeByte(4)
                    writeBytes("alt1")
                    writeShort(0xc000 or firstHost)
                } else name(host)
            }
        }
        return bytes.toByteArray()
    }

    @Test fun hostedMailUsesOnlyFixedProviderEndpoints() {
        assertEquals(discoverMail("gmail.com"), mailFromMx(domain, response("ASPMX.L.Google.com", "alt1.*")))
        assertEquals(discoverMail("gmail.com"), mailFromMx(domain, response("smtp.google.com")))
        assertEquals(discoverMail("outlook.com"), mailFromMx(domain, response("example-org.mail.protection.outlook.com")))
    }

    @Test fun mixedUnknownOrMalformedAnswersStayManual() {
        val google = "smtp.google.com"
        val microsoft = "example-org.mail.protection.outlook.com"
        assertNull(mailFromMx(domain, response()))
        assertNull(mailFromMx(domain, response(google, microsoft)))
        assertNull(mailFromMx(domain, response(google, "mail.example.org")))
        assertNull(mailFromMx(domain, response("fakegoogle.com")))
        assertNull(mailFromMx(domain, response("smtp.google.com.example")))
        assertNull(mailFromMx(domain, response("notmail.protection.outlook.com")))
        assertNull(mailFromMx(domain, response("alt1.*")))
        val valid = response(google)
        assertNull(mailFromMx("different.org", valid))
        for (size in valid.indices) assertNull(mailFromMx(domain, valid.copyOf(size)))
        assertNull(mailFromMx(domain, valid.also { it[2] = 0x83.toByte() }))
    }
}
