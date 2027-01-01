package app.smallthingz.bettermail

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class CredentialRecoveryCrossPackageTest {
    /** Real JCA envelopes and real framework preferences in distinct synthetic
     * package namespaces; isolated injectable key backends model Android's
     * per-UID keystore separation. No real account or physical Keystore. */
    private class Namespace(base: Context, val name: String): ContextWrapper(base) {
        override fun getPackageName() = name
        override fun getSharedPreferences(key: String, mode: Int) =
            baseContext.getSharedPreferences("$name.$key", mode)
        override fun getNoBackupFilesDir() = baseContext.noBackupFilesDir.resolve(name).apply { mkdirs() }
    }
    private class Keys : Credentials.KeyAccess {
        val values = mutableMapOf<String, SecretKey>()
        override fun get(alias: String) = values[alias]
        override fun create(alias: String): SecretKey {
            check(alias !in values)
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { values[alias] = it }
        }
    }
    private fun row(user: String) = JSONObject().put("host", "imap.example.test")
        .put("user",user).put("password","synthetic-"+user)
    private fun packet(rows: List<JSONObject>) = JSONObject().put("format","bettermail-credentials")
        .put("version",1).put("accounts",JSONArray(rows)).put("recoveryRetained",1).toString().toByteArray()
    private fun Context.store() = getSharedPreferences("bettermail.accounts",0)
    private fun Context.archive() = noBackupFilesDir.resolve("credential-vault-recovery")
    @Test fun distinctOldNewOwnerRecoversOnlyAuthenticatedPreviousRowsAndPreservesBothOpaqueOriginals() {
        val base=RuntimeEnvironment.getApplication()
        val old=Namespace(base,CredentialRecovery.OLD)
        val new=Namespace(base,CredentialRecovery.NEW)
        val oldKeys=Keys(); val newKeys=Keys()
        val source=Credentials(old,oldKeys,syncDirectory={})
        source.save(listOf(row("old-owner")),Credentials.SyncSettings("fixture"))
        val original=source.receipt()
        // Simulate exact CE preference copying to a new UID, not old key copying.
        new.store().edit().putString("vault",original.vault).putString("centeral-sync-v1",original.sync)
            .putBoolean("centeral-sync-pending",true).commit()
        val target=Credentials(new,newKeys,syncDirectory={})
        val copied=target.receipt()
        assertEquals(VaultFailure.MISSING_KEY,assertThrows(VaultUnavailable::class.java){target.accounts()}.failure)
        assertTrue(newKeys.values.isEmpty())
        val key=CredentialRecovery.keys(); val challenge=CredentialRecovery.challenge()
        val plain=packet(source.accounts())
        val envelope=CredentialRecovery.seal(plain,key.public,challenge).also { plain.fill(0) }
        // Wrong challenge never reaches the local vault, nor may an empty or
        // stale admitted restore create any alias or archive.
        assertThrows(Exception::class.java) { CredentialRecovery.open(envelope,key.private,ByteArray(32)) }
        val empty=packet(emptyList())
        assertThrows(CredentialImportFailure::class.java) {
            CredentialRecovery.restoreUnreadable(empty,target,copied){}
        }
        assertFalse(new.archive().exists())
        val decrypted=CredentialRecovery.open(envelope,key.private,challenge)
        try {
            assertThrows(IllegalStateException::class.java) {
                CredentialRecovery.restoreUnreadable(decrypted,target,copied){ error("expired") }
            }
            assertFalse(new.archive().exists()); assertEquals(copied,target.receipt())
            val recovered=CredentialRecovery.restoreUnreadable(decrypted,target,copied){}
            assertEquals(1,recovered.added); assertEquals(1,recovered.retained)
        } finally { decrypted.fill(0) }
        val fresh=Credentials(new,newKeys,syncDirectory={})
        assertEquals("old-owner", fresh.accounts().single().getString("user"))
        assertNull(fresh.syncSettings()); assertNotEquals(copied.alias,fresh.receipt().alias)
        val archive=JSONObject(new.archive().listFiles()!!.single().readText())
        assertEquals(copied.vault,archive.getString("vault"))
        assertEquals(copied.sync,archive.getString("sync"))
        assertEquals(copied.alias,archive.getString("alias"))
        assertEquals(copied.pending,archive.getBoolean("pending"))
        assertEquals(original,source.receipt())
        assertEquals("old-owner",source.accounts().single().getString("user"))
        assertEquals(setOf(original.alias),oldKeys.values.keys)
        assertEquals(setOf(fresh.receipt().alias),newKeys.values.keys)
        val later=packet(source.accounts())
        assertThrows(VaultUnavailable::class.java) {
            CredentialRecovery.restoreUnreadable(later,fresh,copied){}
        }
        assertEquals(1,new.archive().listFiles()!!.size)
    }
    @Test fun unreadableSyncAloneRetainsEveryReadableCurrentAccountAndRejectsReplacement() {
        val base=RuntimeEnvironment.getApplication()
        val target=Namespace(base,CredentialRecovery.NEW)
        val keys=Keys()
        Credentials(target,keys,syncDirectory={}).save(listOf(row("current")),Credentials.SyncSettings("fixture"))
        val encrypted=target.store().getString("centeral-sync-v1",null)!!
        val corrupt=android.util.Base64.decode(encrypted,android.util.Base64.NO_WRAP)
        corrupt[corrupt.lastIndex]=(corrupt.last().toInt() xor 1).toByte()
        target.store().edit().putString("centeral-sync-v1",android.util.Base64.encodeToString(corrupt,android.util.Base64.NO_WRAP)).commit()
        val vault=Credentials(target,keys,syncDirectory={})
        val receipt=vault.receipt()
        assertEquals("current",vault.accounts().single().getString("user"))
        assertEquals(VaultFailure.BAD_CIPHER,assertThrows(VaultUnavailable::class.java){vault.syncSettings()}.failure)
        // Defense in depth prevents a caller from dropping readable records.
        assertEquals(VaultFailure.STORAGE,assertThrows(VaultUnavailable::class.java){
            vault.recover(receipt,listOf(row("incoming")))
        }.failure)
        assertFalse(target.archive().exists())
        val recovered=CredentialRecovery.restoreUnreadable(packet(listOf(row("incoming"))),vault,receipt){}
        assertEquals(1,recovered.added)
        val fresh=Credentials(target,keys,syncDirectory={})
        assertEquals(listOf("current","incoming"),fresh.accounts().map{it.getString("user")})
        assertNull(fresh.syncSettings())
        assertEquals(2,keys.values.size)
    }

    @Test fun authorityRetiredAfterDurableArchiveCannotActivateReplacementAlias() {
        val base=RuntimeEnvironment.getApplication()
        val target=Namespace(base,CredentialRecovery.NEW)
        val keys=Keys()
        Credentials(target,keys,syncDirectory={}).save(listOf(row("current")))
        keys.values.clear()
        val vault=Credentials(target,keys,syncDirectory={})
        val exact=vault.receipt()
        var checks=0
        assertThrows(IllegalStateException::class.java) {
            CredentialRecovery.restoreUnreadable(packet(listOf(row("incoming"))),vault,exact) {
                if (++checks == 3) error("authority retired immediately before activation")
            }
        }
        assertEquals(3,checks)
        assertEquals(exact,vault.receipt())
        assertEquals(1,target.archive().listFiles()!!.size)
        assertEquals(exact.vault,JSONObject(target.archive().listFiles()!!.single().readText()).getString("vault"))
        assertFalse(exact.alias in keys.values)
        // A staged new alias may already have been generated. It must never
        // become active; both old opaque data and archive remain exact.
        assertEquals(1,keys.values.size)
    }

}
