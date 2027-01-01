package app.smallthingz.bettermail

import org.json.JSONObject

/** Initial typed read only. No transport write, seed, owner replacement or
 * retained connection. The caller commits only under its exact local receipt. */
internal object AutomaticCredentialRestore {
    // The installed suite provider certificate is already approved; never
    // accept an arbitrary discovered signer as a new automatic trust anchor.
    const val SUITE_SIGNER = "3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe"

    data class Read(val owner: MySyncPassPolicy.Identity, val accounts: List<JSONObject>)

    fun read(
        actual: () -> MySyncPassPolicy.Identity,
        register: (CenteralOwner) -> Unit,
        devices: (CenteralOwner) -> CenteralOwned<List<CenteralDevice>>,
        get: (CenteralOwner, String) -> ByteArray?,
    ): Read? {
        val admitted = actual()
        centeralRequire(admitted.signer == SUITE_SIGNER &&
            MySyncPassPolicy.confirmReview(admitted, admitted) != null, CenteralFailureKind.Permission)
        val owner = CenteralOwner(admitted.account, admitted.epoch, admitted.local).validated()
        register(owner)
        val reply = devices(owner)
        centeralRequire(reply.generation == owner.generation, CenteralFailureKind.OwnerChanged)
        val owned = reply.value
        centeralRequire(owned.size <= 256 && owned.map { it.id }.toSet().size == owned.size &&
            owned.all { centeralAccount(it.id) } &&
            owned.count { it.current } == 1 &&
            owned.single { it.current }.let { it.id == admitted.local && !it.revoked })
        val keys = listOf("vault-v1", "vault-desktop-v1") +
            owned.filterNot { it.revoked }.sortedBy { it.id }.map { AndroidCenteralProvider.deviceKey(it.id) }
        val documents = mutableListOf<ByteArray>()
        val accounts = try {
            for (key in keys) get(owner, key)?.let { documents.add(it) }
            val snapshot = CredentialSnapshot(documents)
            snapshot.merge(emptyList())
        } finally {
            documents.forEach { it.fill(0) }
        }
        centeralRequire(actual() == admitted, CenteralFailureKind.OwnerChanged)
        if (accounts.isEmpty()) return null
        centeralRequire(CredentialSnapshot.saved(accounts).size == accounts.size)
        return Read(admitted, accounts)
    }

    /** Interruptible, bounded-by-the-typed-client-call deadlines provider lane.
     * No native mail worker, local vault access or foreground busy ownership.
     * The caller holds one view-model job; a cancellation interrupts the
     * blocking AAR completion and AndroidCenteralProvider cancels its Call. */
    suspend fun <T> readOnProviderLane(read: () -> T): T =
        kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { read() }

    /** The exact local receipt is checked *after* the last provider identity
     * call. That call can block while a newer local operation becomes visible.
     * The actual app worker serializes the final local recheck and save. */
    fun commit(vault: Credentials, original: VaultReceipt, read: Read,
               current: () -> MySyncPassPolicy.Identity, eligible: () -> Boolean) {
        centeralRequire(current() == read.owner, CenteralFailureKind.OwnerChanged)
        centeralRequire(read.accounts.isNotEmpty() && eligible() &&
            vault.receipt() == original && original.sync == null && !original.pending &&
            vault.accounts().isEmpty() && vault.syncSettings() == null && !vault.hasRecoveryArchive(),
            CenteralFailureKind.OwnerChanged)
        val binding = Credentials.SyncSettings(read.owner.signer, read.owner.account, local = read.owner.local)
        // The single encrypted preferences commit carries the admitted local
        // records and binding; no pending writes, provider seed or put.
        vault.save(read.accounts, binding)
    }
}

/** Main-thread lifecycle receipt, never a timer or a durable pairing state.
 * The first resume belongs to the startup attempt, even if it already
 * failed. Only a later real resume can consume a prior unavailable result. */
internal class InitialCredentialForegroundRetry {
    private var resumed = false
    private var pending: VaultReceipt? = null

    fun unavailable(receipt: VaultReceipt) { pending = receipt }
    fun retire() { pending = null }

    fun resume(eligible: Boolean): VaultReceipt? {
        if (!resumed) {
            resumed = true
            return null
        }
        if (!eligible) return null
        return pending.also { pending = null }
    }
}
