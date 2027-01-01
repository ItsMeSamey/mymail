package app.smallthingz.bettermail

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Genuine Android SharedPreferences and JCA GCM; synthetic isolated key
 * backend, not AndroidKeyStore hardware/physical qualification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VaultRecoveryTest {
    private class Keys: Credentials.KeyAccess {
        val entries = mutableMapOf<String,SecretKey>()
        var made = 0
        var invalid = false
        var rejectNew = false
        override fun get(alias: String): SecretKey? {
            if (invalid && alias == "BetterMail.Login.v1") throw java.security.UnrecoverableKeyException()
            return entries[alias]
        }
        override fun create(alias: String): SecretKey {
            if (rejectNew) throw java.security.KeyStoreException("synthetic unavailable")
            check(!entries.containsKey(alias)); made++
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { entries[alias] = it }
        }
    }
    private fun row(password: String) = JSONObject().put("host","imap.example.test")
        .put("user","fixture").put("password",password)
    private fun app() = RuntimeEnvironment.getApplication()
    private fun store(context: Context) = context.getSharedPreferences("bettermail.accounts",0)
    private fun archive(context: Context) = context.noBackupFilesDir.resolve("credential-vault-recovery")
    private fun assertVault(kind: VaultFailure, work: () -> Unit) {
        assertEquals(kind,assertThrows(VaultUnavailable::class.java) { work() }.failure)
    }

    @Test fun missingOldKeyPreservesExactOpaqueVaultAndSyncBeforeNewKey() {
        val context = app(); val keys = Keys()
        Credentials(context,keys,syncDirectory={}).save(listOf(row("old")), Credentials.SyncSettings("synthetic"))
        val original = Credentials(context,keys,syncDirectory={}).receipt()
        keys.entries.remove(original.alias)
        val recovery = Credentials(context,keys,syncDirectory={})
        assertVault(VaultFailure.MISSING_KEY) { recovery.accounts() }
        assertFalse(archive(context).exists()); assertEquals(original,recovery.receipt())
        val replacement = listOf(row("new"))
        recovery.recover(original,replacement)
        assertEquals(2,keys.made)
        val fresh = Credentials(context,keys,syncDirectory={})
        assertEquals("new",fresh.accounts().single().getString("password"))
        assertNull(fresh.syncSettings()); assertNotEquals(original.alias,fresh.receipt().alias)
        val preserved = JSONObject(archive(context).listFiles()!!.single().readText())
        assertEquals(original.alias,preserved.getString("alias")); assertEquals(original.vault,preserved.getString("vault"))
        assertEquals(original.sync,preserved.getString("sync"))
        assertVault(VaultFailure.STORAGE) { fresh.recover(original,replacement) }
        assertEquals(1,archive(context).listFiles()!!.size)
    }

    @Test fun invalidKeyAndBadTagNeverReadAsEmptyAndPreserveOldKey() {
        val context=app(); val keys=Keys()
        Credentials(context,keys,syncDirectory={}).save(listOf(row("old")))
        keys.invalid=true
        assertVault(VaultFailure.INVALID_KEY) { Credentials(context,keys,syncDirectory={}).accounts() }
        keys.invalid=false
        val raw=store(context).getString("vault",null)!!
        val bytes=android.util.Base64.decode(raw,android.util.Base64.NO_WRAP)
        bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        store(context).edit().putString("vault",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)).commit()
        val recovery=Credentials(context,keys,syncDirectory={}); val original=recovery.receipt()
        assertVault(VaultFailure.BAD_CIPHER) { recovery.accounts() }
        recovery.recover(original,listOf(row("new")))
        assertTrue(keys.entries.containsKey(original.alias))
        assertEquals(original.vault,JSONObject(archive(context).listFiles()!!.single().readText()).getString("vault"))
    }

    @Test fun unavailableNewAliasAfterArchiveLeavesExactOriginalAndRetryDoesNotOverwriteArchive() {
        val context=app(); val keys=Keys()
        Credentials(context,keys,syncDirectory={}).save(listOf(row("old")), Credentials.SyncSettings("synthetic"))
        keys.invalid=true; keys.rejectNew=true
        val vault=Credentials(context,keys,syncDirectory={}); val original=vault.receipt()
        assertVault(VaultFailure.INVALID_KEY) { vault.recover(original,listOf(row("new"))) }
        assertEquals(original,vault.receipt())
        val first=archive(context).listFiles()!!.single(); val exact=first.readBytes()
        assertEquals(original.vault,JSONObject(first.readText()).getString("vault"))
        assertEquals(original.sync,JSONObject(first.readText()).getString("sync"))
        assertTrue(keys.entries.containsKey(original.alias)); assertEquals(1,keys.made)
        keys.rejectNew=false
        vault.recover(original,listOf(row("new")))
        assertArrayEquals(exact,first.readBytes()); assertEquals(2,archive(context).listFiles()!!.size)
        assertTrue(keys.entries.containsKey(original.alias)); assertEquals(2,keys.made)
        assertEquals("new",Credentials(context,keys,syncDirectory={}).accounts().single().getString("password"))
    }

    @Test fun healthyOrChangedOwnerCannotConsumeRecoveryConsent() {
        val context=app(); val keys=Keys()
        val vault=Credentials(context,keys,syncDirectory={})
        vault.save(listOf(row("old"))); val original=vault.receipt()
        assertVault(VaultFailure.STORAGE) { vault.recover(original,listOf(row("new"))) }
        assertEquals("old",vault.accounts().single().getString("password"))
        vault.save(listOf(row("changed")))
        assertVault(VaultFailure.STORAGE) { vault.recover(original,listOf(row("new"))) }
        assertEquals("changed",vault.accounts().single().getString("password"))
        assertFalse(archive(context).exists()); assertEquals(1,keys.made)
    }

    @Test fun archiveFailureAndUncertainCommitNeverLoseOriginalOrClaimSuccess() {
        val context=app();val keys=Keys()
        Credentials(context,keys,syncDirectory={}).save(listOf(row("old")))
        keys.invalid=true
        val failing=Credentials(context,keys,syncDirectory={ throw java.io.IOException() })
        val original=failing.receipt()
        assertVault(VaultFailure.STORAGE) { failing.recover(original,listOf(row("new"))) }
        assertEquals(1,keys.made); assertEquals(original,failing.receipt())
        val uncertain=Credentials(context,keys,commit={false},syncDirectory={})
        assertVault(VaultFailure.COMMIT_UNCERTAIN) { uncertain.recover(original,listOf(row("new"))) }
        assertVault(VaultFailure.COMMIT_UNCERTAIN) { uncertain.accounts() }
        assertEquals(original,Credentials(context,keys,syncDirectory={}).receipt())
        assertTrue(archive(context).listFiles()!!.any {
            JSONObject(it.readText()).getString("vault")==original.vault
        })
    }
}
