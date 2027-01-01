package app.smallthingz.bettermail

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [36], application = android.app.Application::class)
class CredentialPortableImportTest {
    private val plain = """{"format":"bettermail-credentials","version":1,"accounts":[{"host":"imap.example.test","user":"one","password":"synthetic","port":993},{"host":"oauth.example.test","user":"two","refresh":"synthetic-token","clientId":"public-client"}]}""".toByteArray()
    @Test fun portablePlainAndEncryptedWithoutPackageIdentity() {
        val a = CredentialSnapshot.importAbsent(plain, emptyList())
        val encrypted = CredentialFileCrypto.encrypt(plain, "synthetic-passphrase")
        val b = CredentialSnapshot.importAbsent(CredentialFileCrypto.decrypt(encrypted, "synthetic-passphrase"), emptyList())
        assertEquals(2, a.added)
        assertEquals(a.accounts.map { it.toString() }, b.accounts.map { it.toString() })
        assertEquals(993, a.accounts.first().getInt("port"))
        assertEquals("public-client", a.accounts.last().getString("clientId"))
        // Independent Python hashlib/PBKDF2 + cryptography AESGCM fixed
        // documented BMCR1 vector (synthetic fixture only, shared with Rust).
        // SHA256 e388106e6e59c3f6b8c8db03fcba8f1cd6068832197259653a6295c0bf8e1671
        val hex = "424d435231000102030405060708090a0b0c0d0e0f101112131415161718191a1bf927bb9d00df318558fb661770bacf1799668aa0708352d420b919b975b40552dabc508927fbe734db4ae6478610cb877536a21c51c9b8f18acaece331356768730a304f54f2d2e519de9cee754f237c5502e82c942259c4e566c1e63b6edcc604d4240a39d7dee67af27ebb1f47b41625c1f08db4be3773d58fabfbd7b5ad8e3304cca09ba6e88a2c92020b03949d3d59645cd33fe4a31768fa95c8f2e932fcb4d35b882ebd54ae5f16d59b33d63e6732f14d501034c819866085a69b0fce4b3b1203a2e0788a654e9c6c6c995311e4cfc2e8f3e7b72066a18521a099d4b9f157de8d16c882fe0f0ee48450ab09045d7e74629e69243e17cbc916a9755b93748822b231df5cac9bcf5af0da19a3dcad072b124aa467797015b892948b23ca069f9d8bc8"
        val fixture = ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        val expected = """{"format":"bettermail-credentials","version":1,"accounts":[{"host":"IMAP.example.test","user":"demo","password":"synthetic-fixture","port":993},{"host":"oauth.example.test","user":"two","refresh":"synthetic-token","clientId":"public-synthetic","provider":{"mode":"interop"}}]}""".toByteArray()
        val independent = CredentialSnapshot.importAbsent(
            CredentialFileCrypto.decrypt(fixture, "synthetic-only-é"), emptyList())
        assertEquals(2, independent.added)
        assertEquals(CredentialSnapshot.importAbsent(expected, emptyList()).accounts.map { it.toString() },
            independent.accounts.map { it.toString() })
        assertThrows(Exception::class.java) { CredentialFileCrypto.decrypt(fixture, "synthetic-only-e") }
        val damaged = fixture.copyOf()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { CredentialFileCrypto.decrypt(damaged, "synthetic-only-é") }
    }
    @Test fun portableDepth64PreservesUnknownFieldsAnd65IsRefused() {
        fun nested(wrappers: Int): ByteArray {
            var metadata: Any = "synthetic-leaf"
            repeat(wrappers) { metadata = org.json.JSONArray().put(metadata) }
            return org.json.JSONObject().put("format", "bettermail-credentials").put("version", 1)
                .put("accounts", org.json.JSONArray().put(org.json.JSONObject()
                    .put("host", "imap.example.test").put("user", "one").put("password", "synthetic")
                    .put("metadata", metadata))).toString().toByteArray()
        }
        val accepted = nested(61)
        val rows = CredentialSnapshot.importAbsent(accepted, emptyList()).accounts
        var leaf: Any = rows.single().get("metadata")
        repeat(61) { leaf = (leaf as org.json.JSONArray).get(0) }
        assertEquals("synthetic-leaf", leaf)
        val encrypted = CredentialFileCrypto.encrypt(accepted, "synthetic-passphrase")
        assertEquals(rows.single().toString(), CredentialSnapshot.importAbsent(
            CredentialFileCrypto.decrypt(encrypted, "synthetic-passphrase"), emptyList()).accounts.single().toString())
        val refused = nested(62)
        assertThrows(Exception::class.java) { CredentialSnapshot.importAbsent(refused, rows) }
        val encryptedRefused = CredentialFileCrypto.encrypt(refused, "synthetic-passphrase")
        assertThrows(Exception::class.java) { CredentialSnapshot.importAbsent(
            CredentialFileCrypto.decrypt(encryptedRefused, "synthetic-passphrase"), rows) }
        assertEquals("synthetic-leaf", leaf)
        assertEquals(1, rows.size)
    }
    @Test fun rejectsMalformedOrUnsupportedWithoutAdoptingRows() {
        for (bad in listOf(
            """{'format':'bettermail-credentials','version':1,'accounts':[]}""",
            """{"format":"bettermail-credentials","version":1,"version":2,"accounts":[]}""",
            """{"format":"bettermail-credentials","version":1,"accounts":[]} trailing""",
            """{"format":"unknown","version":1,"accounts":[]}""",
            """{"format":"bettermail-credentials","version":1,"accounts":[{"host":"x","user":"y","refresh":"z"}]}"""
        )) assertThrows(Exception::class.java) { CredentialSnapshot.importAbsent(bad.toByteArray(), emptyList()) }
    }
}
