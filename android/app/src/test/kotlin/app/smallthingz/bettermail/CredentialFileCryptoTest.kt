package app.smallthingz.bettermail

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CredentialFileCryptoTest {
    @Test fun restoreChoosesByContentRegardlessOfFilename() {
        fun encrypted(s: String) = CredentialFileCrypto.isEncrypted(s.byteInputStream())
        org.junit.Assert.assertTrue(encrypted("BMCR1test"))
        org.junit.Assert.assertFalse(encrypted("BMCR"))
        org.junit.Assert.assertFalse(encrypted(""" {"version":1}"""))
    }

    @Test fun roundTripAndWrongPassphrase() {
        val content="""{"format":"bettermail-credentials","version":1,"accounts":[]}""".toByteArray()
        val encrypted=CredentialFileCrypto.encrypt(content,"phrase")
        assertArrayEquals(content,CredentialFileCrypto.decrypt(encrypted,"phrase"))
        assertThrows(Exception::class.java){CredentialFileCrypto.decrypt(encrypted,"wrong")}
    }

    @Test fun readsRustCompatibleFile() {
        val fixture=Base64.getDecoder().decode(
            "Qk1DUjEAAQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobJFxeBWhptd1TIEhmWSABkoZSGP2vtIGnbm6j8LGIB9DZXyAI7HjuK7dkaNOlFCfu7hME1wWjyU6SFUoxl3BFhf0bi5tgDvEcZE3ekrI=")
        assertArrayEquals("""{"format":"bettermail-credentials","version":1,"accounts":[]}""".toByteArray(),
            CredentialFileCrypto.decrypt(fixture,"phrase"))
    }
}
