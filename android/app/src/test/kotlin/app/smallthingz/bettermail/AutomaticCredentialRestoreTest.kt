package app.smallthingz.bettermail

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AutomaticCredentialRestoreTest {
    private val local = "a".repeat(64)
    private val remote = "b".repeat(64)
    private val revoked = "c".repeat(64)
    private val admitted = MySyncPassPolicy.Identity(AutomaticCredentialRestore.SUITE_SIGNER, "d".repeat(64), local, "e".repeat(64))
    private fun devices(owner: CenteralOwner) = CenteralOwned(owner.generation, listOf(
        CenteralDevice(remote, "synthetic peer", "desktop", false, false),
        CenteralDevice(local, "synthetic recipient", "android", true, false),
        CenteralDevice(revoked, "synthetic revoked", "desktop", false, true)))
    private fun file(): ByteArray = JSONObject().put("format", "bettermail-credentials").put("version", 1)
        .put("accounts", JSONArray().put(JSONObject().put("host","imap.example.test")
            .put("user","fixture").put("password","synthetic"))).toString().toByteArray()

    @Test fun exactCurrentPeerSnapshotReadAndNoRevokedReader() {
        val keys = mutableListOf<String>()
        var registers = 0
        val restored = AutomaticCredentialRestore.read({ admitted }, { registers++ }, ::devices) { owner,key ->
            assertEquals(admitted.local, owner.local); keys += key
            if (key == AndroidCenteralProvider.deviceKey(remote)) file() else null
        }
        assertEquals(1, registers)
        assertEquals(listOf("vault-v1","vault-desktop-v1",
            AndroidCenteralProvider.deviceKey(local), AndroidCenteralProvider.deviceKey(remote)), keys)
        assertEquals(admitted, restored?.owner)
        assertEquals("fixture", restored?.accounts?.single()?.getString("user"))
        assertNull(AutomaticCredentialRestore.read({ admitted }, {}, ::devices) { _,_ -> null })
    }

    private class Keys : Credentials.KeyAccess {
        private val keys = mutableMapOf<String,javax.crypto.SecretKey>()
        override fun get(alias: String) = keys[alias]
        override fun create(alias: String) = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }
            .generateKey().also { check(keys.putIfAbsent(alias,it)==null) }
    }

    @Test fun exactFinalReceiptAndIdentityProtectAtomicLocalBinding() {
        val context=org.robolectric.RuntimeEnvironment.getApplication()
        val keys=Keys(); val vault=Credentials(context,keys,syncDirectory={})
        val initial=vault.receipt()
        val read=checkNotNull(AutomaticCredentialRestore.read({ admitted }, {}, ::devices) { _,key ->
            if (key==AndroidCenteralProvider.deviceKey(remote)) file() else null
        })
        assertThrows(CenteralFailure::class.java) {
            AutomaticCredentialRestore.commit(vault,initial,read,{ admitted.copy(epoch="f".repeat(64)) },{true})
        }
        assertEquals(initial,vault.receipt())
        assertThrows(CenteralFailure::class.java) {
            AutomaticCredentialRestore.commit(vault,initial,read,{admitted},{false})
        }
        assertEquals(initial,vault.receipt())
        // A real preference save while the last provider identity is being
        // obtained must win over the stale remote candidate.
        val localRow=JSONObject().put("host","imap.example.test").put("user","local-new").put("password","synthetic-local")
        assertThrows(CenteralFailure::class.java) {
            AutomaticCredentialRestore.commit(vault,initial,read,{
                vault.save(listOf(localRow)); admitted
            },{true})
        }
        assertEquals("local-new",vault.accounts().single().getString("user"))
        assertNull(vault.syncSettings())
    }

    @Test fun freshOwnedReadCommitsBindingAndAccountsWithoutPendingWrites() {
        val context=org.robolectric.RuntimeEnvironment.getApplication()
        val keys=Keys();val vault=Credentials(context,keys,syncDirectory={})
        val original=vault.receipt()
        val restored=checkNotNull(AutomaticCredentialRestore.read({admitted},{},::devices) { _,key ->
            if(key==AndroidCenteralProvider.deviceKey(remote)) file() else null
        })
        AutomaticCredentialRestore.commit(vault,original,restored,{admitted},{true})
        val reopened=Credentials(context,keys,syncDirectory={})
        assertEquals("fixture",reopened.accounts().single().getString("user"))
        val binding=checkNotNull(reopened.syncSettings())
        assertEquals(admitted.signer,binding.signer);assertEquals(admitted.account,binding.account);assertEquals(admitted.local,binding.local)
        assertTrue(binding.pending.isEmpty());assertTrue(binding.credentialPending.isEmpty());assertFalse(binding.uncertain)
        assertThrows(CenteralFailure::class.java) { AutomaticCredentialRestore.commit(reopened,original,restored,{admitted},{true}) }
        assertEquals("fixture",reopened.accounts().single().getString("user"))
    }

    @Test fun changedOwnerAndWrongSignerRejectWithoutAdoption() {
        var reads=0
        assertThrows(CenteralFailure::class.java) {
            AutomaticCredentialRestore.read({ admitted.copy(signer="f".repeat(64)) }, { fail("untrusted registration") }, ::devices) { _,_ ->
                fail("untrusted read"); null
            }
        }
        assertThrows(CenteralFailure::class.java) {
            AutomaticCredentialRestore.read({ if(reads==0) admitted else admitted.copy(epoch="f".repeat(64)) },
                {}, ::devices) { _,_ -> reads++; file() }
        }
        assertTrue(reads>0)
    }
    @Test fun blockedInitialProviderReadDoesNotHoldLocalWorkerAndStaleReceiptLoses() = runBlocking {
        val context=org.robolectric.RuntimeEnvironment.getApplication()
        val vault=Credentials(context,Keys(),syncDirectory={})
        val original=vault.receipt()
        val entered=CompletableDeferred<Unit>()
        val release=java.util.concurrent.CountDownLatch(1)
        val worker=java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val pending=async {
                AutomaticCredentialRestore.readOnProviderLane {
                    val read=checkNotNull(AutomaticCredentialRestore.read({admitted},{},::devices) { _,key ->
                        if(key==AndroidCenteralProvider.deviceKey(remote)) {
                            entered.complete(Unit)
                            check(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
                            file()
                        } else null
                    })
                    read to admitted
                }
            }
            try {
                withTimeout(5_000) { entered.await() }
                assertFalse(pending.isCompleted)
                // The real local storage worker can commit without waiting for
                // the provider's deliberately blocked typed credential read.
                val row=JSONObject().put("host","imap.example.test").put("user","local-wins").put("password","synthetic-local")
                withTimeout(5_000) { withContext(worker) { vault.save(listOf(row)) } }
                assertFalse(pending.isCompleted)
                release.countDown()
                val candidate=withTimeout(5_000) { pending.await() }
                withContext(worker) {
                    assertThrows(CenteralFailure::class.java) {
                        AutomaticCredentialRestore.commit(vault,original,candidate.first,{candidate.second},{true})
                    }
                    assertEquals("local-wins",vault.accounts().single().getString("user"))
                    assertNull(vault.syncSettings())
                }
            } finally { release.countDown(); pending.cancelAndJoin() }
        } finally { worker.close() }
    }

    @Test fun cancelledInitialProviderReadInterruptsBlockedTypedCompletion() = runBlocking {
        val entered=CompletableDeferred<Unit>()
        val interrupted=java.util.concurrent.atomic.AtomicBoolean(false)
        val release=java.util.concurrent.CountDownLatch(1)
        val pending=async {
            AutomaticCredentialRestore.readOnProviderLane {
                AutomaticCredentialRestore.read({admitted},{},::devices) { _,key ->
                    if(key==AndroidCenteralProvider.deviceKey(remote)) {
                        entered.complete(Unit)
                        try { check(release.await(5,java.util.concurrent.TimeUnit.SECONDS)) }
                        catch(failure:InterruptedException) { interrupted.set(true); throw failure }
                        file()
                    } else null
                }
            }
        }
        try {
            withTimeout(5_000) { entered.await() }
            withTimeout(5_000) { pending.cancelAndJoin() }
            assertTrue(pending.isCancelled)
            assertTrue("blocked completion interrupted rather than left holding a provider lane",interrupted.get())
        } finally { release.countDown(); pending.cancelAndJoin() }
    }

    @Test fun actualPinnedClientUnavailableLeavesReadableLocalStorageUntouched() = runBlocking {
        val context=org.robolectric.RuntimeEnvironment.getApplication()
        // No real provider, Binder endpoint, network or enrolled owner in
        // this isolated Android fixture. Exercise actual pinned AAR trust/
        // availability admission, not a synthesized result callback.
        assertNull(context.packageManager.resolveContentProvider("app.itsmesamey.mysync.ipc",0))
        val vault=Credentials(context,Keys(),syncDirectory={})
        val initial=vault.receipt()
        val result=AutomaticCredentialRestore.readOnProviderLane {
            val call=com.smallthingz.mysync.client.MySyncClient.inspect(context,
                com.smallthingz.mysync.client.ProviderTrust("app.itsmesamey.mysync",AutomaticCredentialRestore.SUITE_SIGNER),1_000)
            call.completion.toCompletableFuture().get(5,java.util.concurrent.TimeUnit.SECONDS)
        }
        assertEquals(com.smallthingz.mysync.client.Result.Unavailable,result)
        assertEquals(initial,vault.receipt())
        assertTrue(vault.accounts().isEmpty())
        assertNull(vault.syncSettings())
        assertFalse(vault.hasRecoveryArchive())
    }

    @Test fun foregroundRetryConsumesUnavailableOnlyAfterFirstRealResume() {
        val retry=InitialCredentialForegroundRetry()
        val receipt=VaultReceipt("synthetic-key",null,null,false)
        retry.unavailable(receipt) // startup may finish before Activity.onResume
        assertNull(retry.resume(true))
        assertNull(retry.resume(false)) // a local operation owns admission
        assertSame(receipt,retry.resume(true))
        assertNull(retry.resume(true)) // no duplicate without another actual unavailable result
        retry.unavailable(receipt)
        retry.retire() // explicit import/local credential owner wins
        assertNull(retry.resume(true))
    }

    @Test fun foregroundRetryDoesNotAdmitBeforeAnUnavailableRead() {
        val retry=InitialCredentialForegroundRetry()
        assertNull(retry.resume(true))
        assertNull(retry.resume(true))
        val first=VaultReceipt("synthetic-key","old-opaque",null,false)
        val changed=first.copy(vault="new-opaque")
        retry.unavailable(first)
        val actual=retry.resume(true)
        assertSame(first,actual)
        assertNotEquals(changed,actual) // the exact caller worker receipt must still match
        assertNull(retry.resume(true))
    }

}
