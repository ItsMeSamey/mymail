package app.smallthings.email.compat.html.cleaner

import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Independent JDK framing oracle. No stored messages, network, disk or real accounts. */
class ReaderKeysTest {
    private fun sha(write: DataOutputStream.() -> Unit): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val discard = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, off: Int, len: Int) {}
        }
        DataOutputStream(DigestOutputStream(discard, digest)).use(write)
        return digest.digest()
    }

    private fun DataOutputStream.field(s: String) { writeLong(s.length.toLong()); writeChars(s) }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private val owner = ReaderHtmlCache.ProjectionOwner(7, "a\u0000\uD800", -3L, Long.MIN_VALUE,
        "u\uDC00", 13, -200, true)
    private val account = sha { field(owner.account) }.hex() + "-"
    private val folder = account + sha { writeLong(owner.folder) }.hex() + "-"
    private val name = folder + sha { writeLong(owner.id); field(owner.uid) }.hex()

    @Test fun pathsAndRawBodies() {
        assertEquals(account, ProjectionRecord.accountPrefix(owner.account))
        assertEquals(folder, ProjectionRecord.folderPrefix(owner.account, owner.folder))
        assertEquals(name, ProjectionRecord.fileName(owner.account, owner.folder, owner.id, owner.uid))
        for (n in listOf(0, 1, 4095, 4096, 4097, 8193, 262144)) {
            val body = "x".repeat(n) + if (n == 0) "" else "🌊\uD800\u0000"
            assertEquals(sha { writeChars(body) }.hex(), ReaderHtmlCache.shared.contentDigest(body))
        }
    }

    @Test fun projectedAndCanonicalAreDifferentDomains() {
        val style = ReaderHtmlCache.ProjectionStyle(false, true, Int.MIN_VALUE, -1, 3, 4, "quote", "canvas")
        val source = "a".repeat(8191) + "🌊\uD800"
        val projected = ProjectionRecord.address(owner, style, source, 5)
        assertEquals(name, projected.fileName)
        assertArrayEquals(sha {
            field("reader-projection-rust-v1"); writeLong(1); writeLong(5); field(name)
            listOf(13L, -200L, 1L, 0L, 1L, Int.MIN_VALUE.toLong(), -1L, 3L, 4L).forEach { writeLong(it) }
            field("quote"); field("canvas"); field(source)
        }, projected.signature)

        val selected = ReaderHtmlCache.Message(ReaderHtmlCache.shared, 7, owner.account, owner.folder, owner.id, owner.uid)
        val digest = sha { writeChars(source) }.hex()
        for (prefix in listOf(null, "", "p\u0000")) {
            val classes = List(96) { "c" + (it % 5) }
            val policy = HtmlDisplayPolicy("head", prefix, classes)
            val canonical = ProjectionRecord.canonicalAddress(selected, 13, policy, digest, 5)
            assertEquals(name, canonical.fileName)
            assertArrayEquals(sha {
                field("sanitized-reader-sha256-v3"); writeLong(5); field(name); writeLong(13); field("head")
                writeLong(if (prefix == null) 0 else 1)
                if (prefix != null) field(prefix)
                writeLong(classes.size.toLong())
                classes.forEach { field(it) }
                field(digest)
            }, canonical.signature)
        }
    }
}
