package app.smallthingz.bettermail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray

internal object MailEngine {
    val available = try {
        System.loadLibrary("mail_client")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
    val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    // Worker-confined native ownership, set *before* a blocking OAuth poll.
    // Kotlin may cancel its continuation after Rust installed the account.
    val unconfirmedOAuth = OAuthNativeReceipt()
    // Only the single UI native worker accesses this; MCP uses its own
    // thread-local native Client, not this mailbox context.
    val mailboxEpoch = NativeMailboxEpoch()
    @JvmStatic external fun request(input: String): String
    @JvmStatic external fun page(input: String, payloads: Array<ByteArray?>): String
    @JvmStatic external fun attachmentBytes(id: Long, expectedSize: Long): ByteArray?
    @JvmStatic external fun finishRead(): Boolean
    @JvmStatic external fun credentials(): String
}

/** A switch is a read. Updated accounts retain their place, new accounts append. */
internal fun orderedAccounts(records: List<JSONObject>, before: Any?, login: JSONObject): List<JSONObject> {
    if (login === before && records.any { it === login }) return records
    val slots = records.indices.filter { i ->
        val item = records[i]
        item === before || item.optString("user") == login.optString("user") && item.optString("host") == login.optString("host")
    }
    if (slots.isEmpty()) return records + login
    return records.mapIndexedNotNull { i, item ->
        when {
            i == slots.first() -> login
            i in slots -> null
            else -> item
        }
    }
}

/** Display only. Native actions still require an adopted reader page. */
internal data class PendingMailRead(
    val generation: Long, val key: String, val subject: String, val sender: String,
    val preview: String, val accountIndex: Int, val rowId: Int,
)

internal class MailModel @JvmOverloads constructor(
    app: Application,
    private val cachePage: ((JSONObject) -> JSONObject)? = null,
) : AndroidViewModel(app) {
    private suspend fun queryCache(input: JSONObject) = cachePage?.invoke(input) ?: CachedMailNavigation.local(input)

    private class CredentialSyncStepFailure(val step: String, val failure: Throwable) : RuntimeException(failure)
    private inline fun <T> credentialSyncStep(step: String, work: () -> T): T = try { work() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Throwable) { throw CredentialSyncStepFailure(step, failure) }

    private val credentialSyncStatusWriter = CredentialSyncStatusWriter()
    private val lastCredentialStatusFault = java.util.concurrent.atomic.AtomicReference<CredentialSyncStatusFault?>()
    private fun recordCredentialSyncFailure(failure: Throwable?) {
        val source = (failure as? CredentialSyncStepFailure)?.failure ?: failure
        val label = failure?.let { (source as? CenteralFailure)?.kind?.name ?: "Unknown" }
        val step = failure?.let { (failure as? CredentialSyncStepFailure)?.step ?: "setup" }
        val status = try { getApplication<Application>().getSharedPreferences("centeral-sync-status", 0) }
            catch (_: Exception) { null }
        val fault = if(status == null) CredentialSyncStatusFault.OPEN else credentialSyncStatusWriter.record(status,label,step)
        // Diagnostic side effect must not convert a successfully committed
        // account operation to a failure. Report once per fault transition.
        if(lastCredentialStatusFault.getAndSet(fault)!=fault && fault!=null) error(fault.notice)
    }

    val vaultUnavailable = MutableStateFlow<VaultFailure?>(null)
    // An empty account list is not yet a known readable vault at startup.
    // This ends with the local probe, independently of any remote restore.
    val localVaultChecked = MutableStateFlow(false)
    internal class RecoveryTicket internal constructor(internal val receipt: VaultReceipt)
    private var recoveryTicket: RecoveryTicket? = null

    suspend fun prepareVaultRecovery(): RecoveryTicket {
        check(vaultUnavailable.value != null && !mailBusy())
        if (vaultUnavailable.value == VaultFailure.COMMIT_UNCERTAIN)
            throw VaultUnavailable(VaultFailure.COMMIT_UNCERTAIN)
        val receipt = withContext(MailEngine.worker) { vault.receipt() }
        return RecoveryTicket(receipt).also { recoveryTicket = it }
    }
    fun retireVaultRecovery(ticket: RecoveryTicket?) {
        if (ticket != null && recoveryTicket === ticket) recoveryTicket = null
    }

    private suspend fun credentialOperation(allowRecovery: Boolean = false, work: () -> List<JSONObject>) {
        if (!allowRecovery) vaultUnavailable.value?.let { throw VaultUnavailable(it) }
        check(!mailBusy())
        initialRestoreJob?.cancel()
        initialRestoreRetry.retire()
        beginOperation(OperationKind.MUTATION)
        try {
            withContext(NonCancellable) {
                val next = withContext(MailEngine.worker) { work() }
                active = active?.let { old -> next.firstOrNull { owner(it) == owner(old) } }
                update(next)
            }
        } catch (failure: VaultUnavailable) {
            vaultUnavailable.value = failure.failure
            throw failure
        } finally { finishOperation() }
    }

    private fun credentialFailureKind(failure:Throwable):CenteralFailureKind? =
        ((failure as? CredentialSyncStepFailure)?.failure ?: failure).let { (it as? CenteralFailure)?.kind }

    // Worker-confined explicit one-use review of the exact authenticated
    // signer/account/local/epoch. It is never persisted or revived by a
    // foreground timer, and cannot authorize a replacement provider.
    private var reviewedCredentialSeed:MySyncPassPolicy.Identity?=null

    suspend fun discoverMySyncReview():MySyncPassPolicy.Identity = withContext(MailEngine.worker) {
        vaultUnavailable.value?.let { throw VaultUnavailable(it) }
        reviewedCredentialSeed=null
        val context=getApplication<Application>()
        AndroidCenteralProvider(context,AndroidCenteralProvider.currentSigner(context)).passIdentity()
    }

    suspend fun confirmMySyncReview(reviewed:MySyncPassPolicy.Identity) = withContext(MailEngine.worker) {
        vaultUnavailable.value?.let { throw VaultUnavailable(it) }
        reviewedCredentialSeed=null
        val context=getApplication<Application>()
        val actual=AndroidCenteralProvider(context,reviewed.signer).passIdentity()
        val binding=MySyncPassPolicy.confirmReview(reviewed,actual) ?: throw CenteralFailure(CenteralFailureKind.OwnerChanged)
        val prior=vault.syncSettings()
        if(prior!=null && (prior.signer!=binding.signer || prior.account.isNotEmpty()&&prior.account!=binding.account ||
            prior.local.isNotEmpty()&&prior.local!=binding.local) && (prior.uncertain||prior.pending.isNotEmpty()||prior.preferenceKey.isNotEmpty())) throw CenteralFailure(CenteralFailureKind.Uncertain)
        val settings=Credentials.SyncSettings(requireNotNull(binding.signer),requireNotNull(binding.account),
            prior?.pending?:mutableSetOf(),requireNotNull(binding.local),prior?.uncertain?:false,
            prior?.preferenceKey.orEmpty(),prior?.preferenceDigest.orEmpty(),prior?.credentialKey.orEmpty(),
            prior?.credentialCipherDigest.orEmpty(),prior?.credentialPending?:mutableSetOf())
        if(prior==null)settings.pending.addAll(CredentialSnapshot.saved(vault.accounts()).keys)
        if(prior==null||prior.signer!=settings.signer||prior.account!=settings.account||prior.local!=settings.local)
            vault.saveSyncSettings(settings)
        reviewedCredentialSeed=actual
    }

    suspend fun publishCredentialsToCenteral(approvedSigner: String) = credentialOperation {
        val local=vault.accounts()
        val reviewed=reviewedCredentialSeed
        reviewedCredentialSeed=null
        val settings=vault.syncSettings() ?: throw CenteralFailure(CenteralFailureKind.OwnerChanged)
        centeralRequire(settings.signer==approvedSigner&&reviewed!=null,CenteralFailureKind.OwnerChanged)
        syncOnWorker(settings,local,publish=true,register=true,includeLocal=true,reviewedSeed=reviewed)
    }

    private fun syncOnWorker(settings: Credentials.SyncSettings, local: List<JSONObject>,
                             publish:Boolean,register:Boolean=false,includeLocal:Boolean=false,
                             reviewedSeed:MySyncPassPolicy.Identity?=null):List<JSONObject> {
        val context = getApplication<Application>()
        val provider = credentialSyncStep("provider") { AndroidCenteralProvider(context, settings.signer) }
        val client = CenteralReadClient(provider)
        val owner = credentialSyncStep("identity") { client.discover() }
        val admitted=credentialSyncStep("identity"){provider.passIdentity()}
        if(reviewedSeed!=null)centeralRequire(reviewedSeed==admitted,CenteralFailureKind.OwnerChanged)
        val binding=MySyncPassPolicy.SavedBinding(settings.signer,settings.account.ifEmpty{null},settings.local.ifEmpty{null})
        centeralRequire(MySyncPassPolicy.admit(binding,admitted)==MySyncPassPolicy.Admission.Ready,CenteralFailureKind.OwnerChanged)
        fun clearCredentialReceipt(){
            settings.uncertain=false;settings.credentialKey="";settings.credentialCipherDigest=""
            settings.credentialPending.clear()
        }
        if(settings.uncertain||settings.credentialKey.isNotEmpty()||settings.credentialCipherDigest.isNotEmpty()||settings.credentialPending.isNotEmpty()){
            // Existing bool-only receipts cannot be reconstructed. Exact
            // ciphertext equality on the original current-device key is
            // required before clearing any original pending edit.
            val ownKey=AndroidCenteralProvider.deviceKey(requireNotNull(owner.local))
            centeralRequire(settings.credentialKey==ownKey&&centeralAccount(settings.credentialCipherDigest),CenteralFailureKind.Uncertain)
            val encrypted=credentialSyncStep("reconcile-read"){provider.readCredentialCipher(owner,ownKey)}
            centeralRequire(encrypted!=null&&provider.credentialCipherDigest(encrypted)==settings.credentialCipherDigest,CenteralFailureKind.Uncertain)
            val receipt=credentialSyncStep("reconcile-open"){CredentialSnapshot(listOf(provider.openCredentialCipher(owner,requireNotNull(encrypted))))}
            try{centeralRequire(provider.passIdentity()==admitted,CenteralFailureKind.Uncertain)}
            catch(_:Exception){throw CenteralFailure(CenteralFailureKind.Uncertain)}
            settings.pending.removeAll(receipt.acknowledged(local,settings.credentialPending))
            clearCredentialReceipt()
            vault.saveSyncSettings(settings)
            recordCredentialSyncFailure(null)
            // Read-only reconciliation is the entire pass. A later genuine
            // local edit/normal sync may publish the remaining dirty owners.
            return local
        }
        if (register) credentialSyncStep("registration") { provider.registerCredentials(owner) }
        val deviceReply = credentialSyncStep("devices") { provider.credentialDevices(owner) }
        centeralRequire(deviceReply.generation == owner.generation, CenteralFailureKind.OwnerChanged)
        centeralRequire(deviceReply.value.size <= 256 && deviceReply.value.map { it.id }.toSet().size == deviceReply.value.size &&
            deviceReply.value.count { it.current } == 1 && deviceReply.value.none { it.current && it.revoked })
        val devices = deviceReply.value.filterNot { it.revoked }.sortedBy { it.id }
        val current = devices.singleOrNull { it.current }
            ?: throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        val keys = listOf("vault-v1", "vault-desktop-v1") + devices.map { AndroidCenteralProvider.deviceKey(it.id) }
        val snapshots = credentialSyncStep("read") { keys.mapNotNull { provider.readCredentials(owner, it) } }
        // No automatic foreground or local edit may initialize absent
        // credentials. Explicit original review permits only the distinct
        // provider seed operation, which atomically proves its actual
        // historical credential resource empty (even with paired devices).
        val initializing=snapshots.isEmpty()
        if(initializing){
            if(CredentialSnapshot.saved(local).isEmpty()&&settings.pending.isEmpty())return local
            centeralRequire(reviewedSeed!=null,CenteralFailureKind.EmptyUnconfirmed)
        }
        val snapshot = CredentialSnapshot(snapshots)
        if (includeLocal) settings.pending.addAll(snapshot.missing(local))
        if (publish || settings.pending.isNotEmpty()) {
            val bytes = snapshot.publish(local, settings.pending)
            val ownKey = AndroidCenteralProvider.deviceKey(current.id)
            val own = credentialSyncStep("read-own") { provider.readCredentials(owner, ownKey) }
            if (own == null || !own.contentEquals(bytes)) {
                try {
                    credentialSyncStep("publish"){
                        provider.publishCredentials(owner,ownKey,bytes,initializing){sealedDigest->
                            settings.uncertain=true;settings.credentialKey=ownKey
                            settings.credentialCipherDigest=sealedDigest
                            settings.credentialPending.clear();settings.credentialPending.addAll(settings.pending)
                            vault.saveSyncSettings(settings)
                        }
                    }
                } catch(failure:Throwable) {
                    val kind=credentialFailureKind(failure)
                    if(settings.uncertain&&(kind==CenteralFailureKind.Unavailable||kind==CenteralFailureKind.Rejected||
                        kind==CenteralFailureKind.Cancelled)){
                        clearCredentialReceipt();vault.saveSyncSettings(settings)
                    }
                    throw failure
                }
                try{centeralRequire(provider.passIdentity()==admitted,CenteralFailureKind.Uncertain)}
                catch(_:Exception){throw CenteralFailure(CenteralFailureKind.Uncertain)}
                clearCredentialReceipt()
            }
            settings.pending.clear()
        }
        settings.account = owner.account
        val next = if (publish && !register) local else snapshot.merge(local)
        if(next.map{it.toString()}!=local.map{it.toString()}){
            vault.save(next,settings)
            app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(context,next)
        }else vault.saveSyncSettings(settings)
        recordCredentialSyncFailure(null)
        return next
    }

    private fun commitAccountsOnWorker(items: List<JSONObject>) {
        val prior = runCatching { vault.syncSettings() }.getOrNull()
        val settings = prior ?: automaticSyncSettings(items)
        if (settings != null) settings.pending.addAll(CredentialSnapshot.changed(vault.accounts(), items))
        // Persist the dirty owners in the same encrypted preferences transaction as the accounts.
        vault.save(items, settings)
        if (settings != null && settings.pending.isNotEmpty() && !settings.uncertain && settings.local.isNotEmpty()) {
            runCatching { syncOnWorker(settings, items, publish = true, register = false) }
                .onFailure { android.util.Log.w("MyMail", "MySync credential sync pending") }
        }
    }

    private fun automaticSyncSettings(local: List<JSONObject>): Credentials.SyncSettings? =
        vault.syncSettings()?.takeIf{it.local.isNotEmpty()}

    /** Genuinely empty readable first installation only. A failed/archived
     * original vault, pending sign-in or pre-existing binding is never
     * interpreted as a new owner or silently overwritten. */
    private fun initialRestoreEligible(context: Application): Boolean =
        vaultUnavailable.value == null && !context.noBackupFilesDir.resolve("pending-microsoft").exists() &&
            context.checkSelfPermission(AndroidCenteralProvider.PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // Local admission is worker-confined; never retain a remote read under the
    // native worker when the caller is ordinary first-install startup.
    private fun initialRestoreReceipt(local: List<JSONObject>): VaultReceipt? {
        if (local.isNotEmpty() || vaultUnavailable.value != null || vault.hasRecoveryArchive()) return null
        val before = vault.receipt()
        if (before.sync != null || before.pending) return null
        return before.takeIf { initialRestoreEligible(getApplication<Application>()) }
    }

    private fun initialRestoreProvider(context: Application): AndroidCenteralProvider {
        val signer = AndroidCenteralProvider.currentSigner(context)
        centeralRequire(signer == AutomaticCredentialRestore.SUITE_SIGNER, CenteralFailureKind.Permission)
        return AndroidCenteralProvider(context, signer)
    }

    private fun readInitialRestore(provider: AndroidCenteralProvider) =
        AutomaticCredentialRestore.read(provider::passIdentity, provider::registerCredentials,
            provider::credentialDevices, provider::readCredentials)

    private fun automaticInitialRestore(local: List<JSONObject>): List<JSONObject>? {
        val before = initialRestoreReceipt(local) ?: return null
        val context = getApplication<Application>()
        val provider = initialRestoreProvider(context)
        val read = readInitialRestore(provider) ?: return null
        AutomaticCredentialRestore.commit(vault, before, read, provider::passIdentity) { initialRestoreEligible(context) }
        app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(context,read.accounts)
        return read.accounts
    }

    // Only this exact model owns the first-install read. The provider can be
    // unavailable or slow without preventing local navigation/backup import.
    private var initialRestoreJob: Job? = null
    private val initialRestoreRetry = InitialCredentialForegroundRetry()

    /** Called by the actual Activity onResume, not a scheduled poll. */
    internal fun initialCredentialForegroundResume() {
        initialRestoreRetry.resume(started && !mailBusy() && !credentialImportPending && !polling &&
            records.isEmpty() && vaultUnavailable.value == null && initialRestoreJob?.isActive != true &&
            route != "add-account" && route != "settings-add-account")?.let { launchInitialRestore(expectedReceipt = it) }
    }

    internal fun launchInitialRestore(expectedReceipt: VaultReceipt? = null,
        readCandidate: (() -> Pair<AutomaticCredentialRestore.Read, MySyncPassPolicy.Identity>?)? = null): Job? {
        initialRestoreJob?.takeIf { it.isActive }?.let { return it }
        if (mailBusy() || records.isNotEmpty()) return null
        initialRestoreRetry.retire()
        initialRestoreJob = viewModelScope.launch {
            val context = getApplication<Application>()
            var attemptedReceipt: VaultReceipt? = null
            try {
                val before = withContext(MailEngine.worker) { initialRestoreReceipt(vault.accounts()) } ?: return@launch
                if (expectedReceipt != null && before != expectedReceipt) return@launch
                attemptedReceipt = before
                val candidate = AutomaticCredentialRestore.readOnProviderLane {
                    if (readCandidate != null) readCandidate() else {
                        val provider = initialRestoreProvider(context)
                        val read = readInitialRestore(provider) ?: return@readOnProviderLane null
                        // Same exact provider identity, checked after the body read.
                        val identity = provider.passIdentity()
                        centeralRequire(identity == read.owner, CenteralFailureKind.OwnerChanged)
                        read to identity
                    }
                } ?: return@launch
                // No foreground busy during remote reads. Reserve only the
                // short local durable transaction, after checking current UI
                // ownership. An intervening local action wins without waiting.
                if (mailBusy() || credentialImportPending || polling || records.isNotEmpty() ||
                    route == "add-account" || route == "settings-add-account") return@launch
                beginOperation(OperationKind.MUTATION)
                try {
                    withContext(NonCancellable) {
                        withContext(MailEngine.worker) {
                            AutomaticCredentialRestore.commit(vault, before, candidate.first, { candidate.second }) {
                                initialRestoreEligible(context)
                            }
                            app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(context,candidate.first.accounts)
                        }
                        update(candidate.first.accounts)
                    }
                    withContext(MailEngine.worker) { recordCredentialSyncFailure(null) }
                } finally { finishOperation() }
                if (canRestoreInbox() && !mailBusy() && !navigationPending) unified()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: VaultUnavailable) { reportStartupVaultFailure(failure) }
            catch (failure: Exception) {
                try {
                    withContext(MailEngine.worker) {
                        // An interrupted/superseded attempt cannot replace a newer
                        // local account or explicit connection status.
                        if (vaultUnavailable.value == null && vault.accounts().isEmpty() && vault.syncSettings() == null)
                            recordCredentialSyncFailure(failure)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (localFailure: VaultUnavailable) { reportStartupVaultFailure(localFailure) }
                catch (_: Exception) { error("Could not check saved accounts before recording MySync credential status.") }
                // A future real foreground resume can retry only a typed
                // unavailable initial read. No immediate repeat, pending
                // timer, background loop or durable binding is created.
                if (credentialFailureKind(failure) == CenteralFailureKind.Unavailable && records.isEmpty() &&
                    vaultUnavailable.value == null) attemptedReceipt?.let(initialRestoreRetry::unavailable)
                android.util.Log.w("MyMail", "MySync credential sync pending: ${credentialFailureKind(failure)}")
            }
        }
        return initialRestoreJob
    }

    suspend fun exportCredentials(uri: android.net.Uri, passphrase: String? = null) = withContext(MailEngine.worker) {
        val entries = vault.accounts().filter { it.has("password") || it.has("refresh") }
        val document = JSONObject().put("format", "bettermail-credentials").put("version", 1)
            .put("accounts", JSONArray(entries)).toString().toByteArray(Charsets.UTF_8)
        require(document.size <= 256 * 1024) { "Credential file too large" }
        val output = if (passphrase == null) document else CredentialFileCrypto.encrypt(document, passphrase)
        getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(output) }
    }

    private var credentialImportPending = false
    private suspend fun admitCredentialImport(allowRecovery: Boolean = false, work: () -> List<JSONObject>) {
        if (credentialImportPending) throw CredentialImportFailure(CredentialImportStage.BUSY)
        credentialImportPending = true
        try {
            val admitted = withTimeoutOrNull(30_000) {
                while (mailBusy()) combine(busy, localDraftBusy) { a, b -> !a && !b }.first { it }
                true
            } ?: false
            if (!admitted || mailBusy()) throw CredentialImportFailure(CredentialImportStage.BUSY)
            credentialOperation(allowRecovery, work)
        } finally { credentialImportPending = false }
    }

    suspend fun importCredentials(uri: android.net.Uri, passphrase: String? = null,
                                  ticket: RecoveryTicket? = null): PortableImportSummary {
        val admitted = ticket != null && recoveryTicket === ticket
        if (admitted) recoveryTicket = null
        if (ticket != null && !admitted) throw CredentialImportFailure(CredentialImportStage.EXPIRED_RECOVERY)
        var summary = PortableImportSummary(0, 0, 0)
        admitCredentialImport(allowRecovery = admitted) {
        val input = credentialImportStage(CredentialImportStage.READ) {
            checkNotNull(getApplication<Application>().contentResolver.openInputStream(uri)).use {
                val limit = 256 * 1024 + 49
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (out.size() <= limit) {
                    val n = it.read(buffer, 0, minOf(buffer.size, limit + 1 - out.size()))
                    if (n < 0) break
                    check(n > 0)
                    out.write(buffer, 0, n)
                }
                require(out.size() <= limit)
                out.toByteArray()
            }
        }
        val bytes = if (passphrase == null) input else credentialImportStage(CredentialImportStage.DECRYPT) {
            CredentialFileCrypto.decrypt(input, passphrase)
        }
        try {
            if (admitted) {
                val readable = vault.readableAccountsForRecovery()
                val recovered = credentialImportStage(CredentialImportStage.FORMAT) { CredentialSnapshot.importAbsent(bytes, readable) }
                if (recovered.added + recovered.same + recovered.conflicts == 0)
                    throw CredentialImportFailure(CredentialImportStage.FORMAT)
                vault.recover(requireNotNull(ticket).receipt, recovered.accounts)
                app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), recovered.accounts)
                summary = PortableImportSummary(recovered.added, recovered.same, recovered.conflicts, archivedOriginal = true)
                return@admitCredentialImport recovered.accounts
            }
            val local = vault.accounts()
            vault.syncSettings() // Never import into an otherwise unreadable credential store.
            val recovered = credentialImportStage(CredentialImportStage.FORMAT) { CredentialSnapshot.importAbsent(bytes, local) }
            val next = recovered.accounts
            summary = PortableImportSummary(recovered.added, recovered.same, recovered.conflicts)
            if (recovered.added > 0) {
                commitAccountsOnWorker(next)
                app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), next)
            }
            next
        } finally { bytes.fill(0); input.fill(0) }
        }
        if (summary.archivedOriginal) vaultUnavailable.value = null
        return summary
    }

    data class PortableImportSummary(val added: Int, val same: Int, val conflicts: Int,
                                     val archivedOriginal: Boolean = false)
    data class BridgeImportSummary(val added: Int, val same: Int, val conflicts: Int,
                                   val retained: Int, val archivedOriginal: Boolean)
    /** Exceptional, one-time package handoff. The old app's explicit consent
     * is separate from the new owner's exact unreadable-vault ticket. */
    suspend fun importRecoveredCredentials(sealed: CredentialRecovery.Sealed, key: java.security.PrivateKey,
                                             challenge: ByteArray, started: Long,
                                             ticket: RecoveryTicket? = null): BridgeImportSummary {
        val admitted = ticket != null && recoveryTicket === ticket
        if (admitted) recoveryTicket = null
        if (ticket != null && !admitted) throw CredentialImportFailure(CredentialImportStage.EXPIRED_RECOVERY)
        var summary = BridgeImportSummary(0, 0, 0, 0, false)
        fun requireLive() {
            if (android.os.SystemClock.elapsedRealtime() - started !in 0..CredentialRecovery.SESSION_MS ||
                !CredentialRecovery.trusted(getApplication<Application>(), CredentialRecovery.OLD))
                throw CredentialImportFailure(CredentialImportStage.EXPIRED_RECOVERY)
        }
        admitCredentialImport(allowRecovery = admitted) {
            requireLive()
            val bytes = credentialImportStage(CredentialImportStage.DECRYPT) { CredentialRecovery.open(sealed, key, challenge) }
            try {
                if (admitted) {
                    val recovered = CredentialRecovery.restoreUnreadable(bytes, vault, requireNotNull(ticket).receipt, ::requireLive)
                    app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), recovered.accounts)
                    summary = BridgeImportSummary(recovered.added, recovered.same, recovered.conflicts, recovered.retained, true)
                    return@admitCredentialImport recovered.accounts
                }
                val local = vault.accounts()
                val settings = vault.syncSettings()
                val recovered = credentialImportStage(CredentialImportStage.FORMAT) {
                    CredentialSnapshot.recoverAbsent(bytes, local)
                }
                requireLive()
                summary = BridgeImportSummary(recovered.added, recovered.same, recovered.conflicts, recovered.retained, false)
                if (recovered.added > 0) {
                    // No immediate provider publish or seed. Keep the existing
                    // bound owner's pending revisions, if one already exists.
                    settings?.pending?.addAll(CredentialSnapshot.changed(local, recovered.accounts))
                    vault.save(recovered.accounts, settings)
                    app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), recovered.accounts)
                }
                recovered.accounts
            } finally { bytes.fill(0) }
        }
        if (summary.archivedOriginal) vaultUnavailable.value = null
        return summary
    }

    suspend fun importCredentialsFromCenteral(approvedSigner: String) = credentialOperation {
        val local=vault.accounts()
        val settings=vault.syncSettings() ?: throw CenteralFailure(CenteralFailureKind.OwnerChanged)
        centeralRequire(settings.signer==approvedSigner,CenteralFailureKind.OwnerChanged)
        syncOnWorker(settings, local, publish=false,includeLocal=true)
    }

    suspend fun synchronizeCredentials() = credentialOperation {
        val local = vault.accounts()
        val settings=vault.syncSettings() ?: return@credentialOperation automaticInitialRestore(local) ?: local
        centeralRequire(settings.local.isNotEmpty(),CenteralFailureKind.OwnerChanged)
        syncOnWorker(settings, local, publish = true, register = true, includeLocal = true)
    }

    private var credentialSyncRetryJob: Job? = null
    fun synchronizeCredentialsEventually() = scheduleCredentialSyncRetry(immediate = true)

    private fun scheduleCredentialSyncRetry(immediate: Boolean = false) {
        if (credentialSyncRetryJob?.isActive == true) return
        credentialSyncRetryJob = viewModelScope.launch {
            var pauseMillis = if (immediate) 0L else 1_000L
            while (true) {
                if (pauseMillis > 0) delay(pauseMillis)
                if (mailBusy()) {
                    delay(250)
                    continue
                }
                val failure = try { synchronizeCredentials(); return@launch }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { failure }
                withContext(MailEngine.worker) { recordCredentialSyncFailure(failure) }
                val kind = credentialFailureKind(failure)
                if (kind != CenteralFailureKind.Unavailable) return@launch
                android.util.Log.w("MyMail", "MySync credential sync pending: $kind")
                pauseMillis = if (pauseMillis == 0L) 1_000L else (pauseMillis * 2).coerceAtMost(60_000L)
            }
        }
    }

    val page = MutableStateFlow(JSONObject())
    enum class OperationKind { IDLE, NAVIGATION, REFRESH, MUTATION }
    val busy = MutableStateFlow(false) // progress/serialization, not a UI-wide disable switch
    val operationKind = MutableStateFlow(OperationKind.IDLE)
    val mutationBusy = MutableStateFlow(false)
    private data class DeferredNavigation(val label: String, val execute: () -> Boolean)
    private val deferredNavigation = LatestMailNavigation<DeferredNavigation>()
    private val refreshMutations = RefreshMailboxMutations()
    private var routeEpoch = 0L
    private var readerEpoch = 0L
    private val refreshSelection = MailRefreshSelectionReceipt<JSONObject>()
    fun refreshSelectionOrigin(target: JSONObject): JSONObject? =
        refreshSelection.origin(target, page.value, routeEpoch)
    private fun mailBusy() = busy.value || localDraftBusy.value
    private fun beginOperation(kind: OperationKind) {
        check(!busy.value)
        operationKind.value = kind
        mutationBusy.value = kind == OperationKind.MUTATION
        busy.value = true
    }
    // The displayed page may lead the single mutation worker. Keep the latter's
    // replies private until its queued actions finish and it adopts the latest tap.
    private var backgroundPage: JSONObject? = null
    private var preview: CachedMailNavigation? = null
    private var loadingPreview: Job? = null
    private val previewDispatcher: kotlinx.coroutines.CoroutineDispatcher? = null
    private var passiveOperations = 0
    private val passiveWorkerBusy get() = passiveOperations > 0
    private val navigationPending get() = passiveWorkerBusy || mailBusy() || transfers.isNotEmpty() || preview != null || loadingPreview != null
    private val visibleAccount get() = if (preview == null) active else
        preview?.owner?.let { UnifiedMailboxRoute.currentRecord(records, it) }

    private fun publishPage(view: JSONObject) {
        if (preview == null) page.value = view else backgroundPage = view
    }

    fun hiddenFolders(host: String, user: String) =
        MailAccountPreferences(getApplication<Application>(), host, user).hiddenFolders

    private fun accountIds(items: List<JSONObject> = records) = JSONArray(items.map { record ->
        if (record.has("pending")) JSONObject.NULL else identity(record).apply {
            val hidden = hiddenFolders(getString("host"), getString("user"))
            if (hidden.isNotEmpty()) put("hiddenFolders", JSONArray(hidden.toList()))
        }
    })

    suspend fun settingsFolders(index: Int): List<JSONObject> {
        val record = records.getOrNull(index)?.takeUnless { it.has("pending") } ?: return emptyList()
        val target = owner(record) ?: return emptyList()
        val view = page.value
        fun folders(unified: JSONObject) = unified.optJSONArray("accountCounts")?.objects()
            ?.singleOrNull { owner(it.optJSONObject("owner")) == target }?.optJSONArray("folders")
        val current = if (view.optBoolean("unified")) folders(view)
            else view.optJSONArray("folders").takeIf { owner(view.optJSONObject("draftOwner")) == target }
        if (current != null) return current.objects()
        val ids = JSONArray().put(identity(record))
        val result = withContext(CachedMailNavigation.dispatcher) {
            queryCache(UnifiedFolders.request(directory, ids, UnifiedFolders.INBOX))
        }
        if (owner(records.getOrNull(index)) != target) return emptyList()
        return folders(result)?.objects().orEmpty()
    }

    fun folderPreferencesChanged() {
        val current = page.value
        if (reading || draft != null || !MailEngine.available) return
        if (current.optBoolean("unified")) openUnified(UnifiedFolders.current(current))
    }

    private fun openPreview(target: CachedMailNavigation, origin: JSONObject? = null) {
        if (polling || oauthLease != null || draft != null || route.isNotEmpty()) return
        val owner = target.owner
        if (owner != null && UnifiedMailboxRoute.currentRecord(records, owner) == null) return
        val snapshot = records
        val ids = accountIds()
        val epoch = routeEpoch
        val alreadyReading = reading
        loadingPreview = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val result = withContext(previewDispatcher ?: CachedMailNavigation.dispatcher) {
                    target.open(directory, ids, true) { queryCache(it) }
                } ?: return@launch
                if (loadingPreview !== coroutineContext[Job] || epoch != routeEpoch || alreadyReading && !reading || draft != null ||
                    target.key != null && (-1 to target.key) in hiddenFor(result) ||
                    owner != null && UnifiedMailboxRoute.currentRecord(records, owner) == null ||
                    owner == null && records !== snapshot) return@launch
                deferredNavigation.take()
                if (preview == null) backgroundPage = page.value
                preview = target
                pendingRead.value = null
                reading = target.key != null
                fromUnified = target.route != null && reading
                readerOrigin = origin.takeIf { fromUnified }
                if (!reading) filter = ""
                page.value = result
                refreshHidden()
                adoptCounts(result)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Cache misses use the already validated worker navigation. */ }
            finally {
                if (loadingPreview === coroutineContext[Job]) {
                    loadingPreview = null
                    drainNavigation()
                }
            }
        }
        loadingPreview?.start()
    }

    private fun attachPreview(target: CachedMailNavigation, foreground: Boolean) {
        beginOperation(OperationKind.NAVIGATION)
        val owner = target.owner
        val read = foreground && reading && target.key != null
        viewModelScope.launch {
            var opened: JSONObject? = null
            try {
                if (owner != null) checkNotNull(UnifiedMailboxRoute.currentRecord(records, owner))
                val lease = if (owner == null) null else AtomicReference<NativeMailboxEpoch.Lease?>()
                val snapshot = checkNotNull(target.open(directory, accountIds(), read) {
                    call(it, routeLease = lease, requireLease = it.optString("action") == "read")
                })
                active = owner?.let { checkNotNull(UnifiedMailboxRoute.currentRecord(records, it)) }
                transfers.takeWhile { it.preview === target }.forEach { it.preview = null }
                if (foreground && preview === target) {
                    preview = null
                    backgroundPage = null
                    preference.edit().putBoolean("unified", owner == null || fromUnified).apply()
                    page.value = snapshot
                    if (target.fillMissing && owner == null) opened = snapshot
                    if (read && reading && snapshot.optJSONArray("rows")?.optJSONObject(snapshot.optInt("selected"))?.opt("read") == false) {
                        syncRead(snapshot, JSONObject().put("action", "read").put("folder", snapshot.getInt("folder"))
                            .put("id", snapshot.getInt("selected")).put("key", target.key), target.route, lease)
                    }
                } else backgroundPage = snapshot
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                transfers.removeAll { it.preview === target }
                active = null
                backgroundPage = null
                if (foreground && preview === target) {
                    preview = null
                    reading = false
                    fromUnified = false
                    page.value = JSONObject()
                }
                error("Cached mailbox changed. Open the account again.")
            } finally { finishOperation() }
            opened?.let(::fetchMissing)
        }
    }

    private class Transfer(val account: Pair<String,String>, val unified: Boolean,
        val folder: String, val keys: Set<String>, val action: String, val destination: String?,
        var preview: CachedMailNavigation?, var ready: Boolean = false) {
        val removes get() = action == "move" || action == "trash"
    }
    private val transfers = ArrayDeque<Transfer>()
    // A cached preview may have been read before the worker committed a move.
    // Keep confirmed removals masked until the preview is rebound to a fresh page.
    private val previewRemovals = mutableListOf<Transfer>()
    private var runningTransfer: Transfer? = null
    val hidden = MutableStateFlow(emptySet<Pair<Int,String>>())

    fun source(view: JSONObject, index: Int): JSONObject? {
        if (!view.optBoolean("unified")) return view
        return UnifiedMailboxRoute.sourceMetadata(view,index)
    }

    private fun folderKey(view: JSONObject) = view.optJSONArray("folders")
        ?.optJSONObject(view.optInt("folder",-1))?.optString("key")

    private fun refreshHidden() { hidden.value = hiddenFor(listPage()) }

    fun hiddenFor(view: JSONObject): Set<Pair<Int, String>> =
        (transfers + previewRemovals).filter { it.removes }.flatMap { t ->
            if (view.optBoolean("unified")) {
                val source = UnifiedMailboxRoute.source(view,t.account)
                if (source == null || source.folderKey != t.folder ||
                    UnifiedMailboxRoute.currentRecord(records,t.account) == null) emptyList()
                else t.keys.map { source.index to it }
            } else if (folderKey(view) != t.folder || owner(view.optJSONObject("draftOwner")) != t.account) emptyList()
            else t.keys.map { -1 to it }
        }.toSet()

    fun transfer(view: JSONObject, rows: List<JSONObject>, action: String, destinations: Map<Int, String>?,
                 keepReader: Boolean = false): (() -> Unit)? {
        val readerBatch = reading && fromUnified && view === readerOrigin && action == "trash"
        if (view !== page.value && !readerBatch || rows.isEmpty()) return null
        if (rows.any { view.optJSONArray("rows")?.optJSONObject(it.optInt("id", -1)) !== it }) return null
        val unified = view.optBoolean("unified")
        val sourcePreview = when {
            readerBatch || unified && operationKind.value == OperationKind.NAVIGATION ->
                CachedMailNavigation(null, UnifiedFolders.current(view))
            preview != null -> preview
            reading && operationKind.value == OperationKind.NAVIGATION ->
                CachedMailNavigation.reader(view, rows.first().getInt("id")) ?: return null
            else -> null
        }
        val groups = rows.groupBy { it.optInt("accountIndex", -1) }
        if (!unified && groups.keys != setOf(-1)) return null
        if (action == "copy" || action == "move") {
            if (destinations?.keys != groups.keys) return null
        } else if (destinations != null) return null

        // Validate every group before publishing any work. Only stable identities
        // survive the page changes caused by earlier accounts in this batch.
        val items = groups.map { (index, selected) ->
            val route = if (unified) UnifiedMailboxRoute.capture(view, selected) ?: return null else null
            val source = route?.source?.value ?: view
            val account = route?.source?.owner ?: owner(source.optJSONObject("draftOwner")) ?: return null
            val folder = route?.source?.folderKey ?: folderKey(source) ?: return null
            val keys = route?.rows?.mapTo(hashSetOf()) { it.key }
                ?: selected.mapTo(hashSetOf()) { it.opt("key") as? String ?: return null }
            if (keys.size != selected.size || unified && UnifiedMailboxRoute.currentRecord(records, account) == null ||
                (transfers + previewRemovals).any { it.removes && it.account == account && it.folder == folder && it.keys.any(keys::contains) }) return null
            val destination = destinations?.get(index)
            if (destination != null && (destination == folder ||
                    uniqueIndex(source.optJSONArray("folders")) { it.opt("key") == destination } == null)) return null
            Transfer(account, unified, folder, keys, action, destination, sourcePreview)
        }
        transfers.addAll(items)
        if (!items.first().removes) {
            items.forEach { it.ready = true }
            drainNavigation()
            return {}
        }
        // Use the same account-scoped mask as the visible list. A removal
        // in another account may share the pending message's provider key.
        val opening = pendingRead.value
        val removed = opening?.takeIf { intent ->
            view === listPage() && groups[intent.accountIndex]?.any { it.opt("key") == intent.key } == true
        }
        if (!reading && opening == null && operationKind.value == OperationKind.NAVIGATION) ++readerEpoch
        if (!keepReader || action != "trash") reading = false
        refreshHidden()
        if (removed != null) cancelOpening(removed.generation)
        val timer = viewModelScope.launch {
            delay(4500)
            items.forEach { it.ready = true }
            drainNavigation()
        }
        return {
            if (!items.first().ready && timer.isActive) {
                timer.cancel()
                transfers.removeAll(items.toSet())
                refreshHidden()
                drainNavigation()
            }
        }
    }

    private fun confirmRemoval(reply: JSONObject) {
        val transfer = runningTransfer ?: return
        if (!transfer.removes || preview == null && loadingPreview == null &&
            !(reading && fromUnified && readerOrigin != null)) return
        if (reply.optBoolean("live") && !reply.optBoolean("stale") && !reply.has("error") &&
            owner(reply.optJSONObject("draftOwner")) == transfer.account && folderKey(reply) == transfer.folder &&
            reply.optJSONArray("rows")?.objects()?.none { it.optString("key") in transfer.keys } == true)
            previewRemovals.add(transfer)
    }

    private fun startTransfer(t: Transfer): Boolean {
        val view = backgroundPage ?: page.value
        if (t.unified != view.optBoolean("unified")) return false
        val unifiedSource = if (t.unified) UnifiedMailboxRoute.source(view,t.account) ?: return false else null
        val index = unifiedSource?.index ?: -1
        val source = unifiedSource?.value ?: source(view,index) ?: return false
        if ((unifiedSource?.folderKey ?: folderKey(source)) != t.folder ||
            (unifiedSource?.owner ?: owner(source.optJSONObject("draftOwner"))) != t.account ||
            t.unified && UnifiedMailboxRoute.currentRecord(records,t.account) == null) return false
        val rows = view.optJSONArray("rows")?.objects()?.filter {
            it.optInt("accountIndex",-1) == index && it.optString("key") in t.keys
        } ?: return false
        if (rows.size != t.keys.size || rows.map { it.optString("key") }.toSet() != t.keys) return false
        val changes = JSONObject()
        if (t.destination != null) {
            val dest = uniqueIndex(source.optJSONArray("folders")) { it.opt("key") == t.destination } ?: return false
            changes.put("destination", dest)
        }
        if (t.unified) {
            val route = UnifiedMailboxRoute.capture(view, rows, changes.opt("destination")) ?: return false
            if (route.destination != t.destination) return false
            changes.put("unifiedIds", JSONArray(route.rows.map { it.rowId }))
        }
        if (!MailEngine.available) return false
        runningTransfer = t
        send("batch", org.json.JSONArray(rows.map { it.getString("key") }), t.action, changes, origin = view)
        return true
    }

    private fun drainNavigation() {
        if (mailBusy() || passiveWorkerBusy || loadingPreview != null) return
        if (!refreshMutations.isEmpty) {
            val current = page.value
            if (!refreshMutations.mayDrain(scope(current), readerEpoch, liveMailbox(current))) {
                refreshMutations.clear()
                error("Queued mail actions not sent: mailbox changed. Try again.")
            } else {
                val mutation = refreshMutations.take()
                if (mutation != null) {
                    val folders = if (mutation.operation.needsTarget) folderKeys(current) else emptyList()
                    val target = mutation.resolve(messageKeys(current), folders, current.optBoolean("trash"))
                    if (target == null || (target >= 0 && target == current.optInt("folder", -1))) {
                        refreshMutations.clear()
                        error("Queued mail actions not sent: message or destination changed. Try again.")
                    } else {
                        val options = JSONObject()
                        if (target >= 0) options.put("destination", target)
                        send("batch", JSONArray(mutation.keys), mutation.operation.wire, options)
                        return
                    }
                }
            }
        }
        while (transfers.isNotEmpty()) {
            val first = transfers.first()
            if (!first.ready) return
            first.preview?.let { return attachPreview(it, foreground = false) }
            if (startTransfer(first)) return
            transfers.removeFirst()
            refreshHidden()
            error(if (!MailEngine.available) "Mail engine unavailable" else "Message, account or folder changed. Refresh the mailbox.")
        }
        preview?.let { return attachPreview(it, foreground = true) }
        val next = deferredNavigation.take()
        if (next != null && !next.execute()) error("${next.label} not opened: mailbox or settings changed. Try again.")
        if (!navigationWaiting && !busy.value) pendingRead.value = null
        resumeMailbox()
    }

    val navigationWaiting get() = deferredNavigation.hasPending || loadingPreview != null
    private var requestedRefresh: MailNavigationScope? = null
    fun requestRefresh() {
        if (reading || route.isNotEmpty() || draft != null || searching) return
        requestedRefresh = scope(page.value)
        resumeMailbox()
    }

    // Only the Rust mailto parser supplies editable fields. Keep pending links
    // in the retained model, never in the saved state or on disk.
    private val links = ArrayDeque<String>()
    private val parseLink: (String) -> JSONObject = { link ->
        check(MailEngine.available)
        JSONObject(MailEngine.request(JSONObject().put("action", "mailto").put("path", link).toString()))
    }
    private var prefill: JSONObject? = null
    val readyLink = MutableStateFlow<JSONObject?>(null)

    fun enqueueMailto(link: String) {
        if (links.lastOrNull() != link) links.addLast(link)
        resumeMailbox()
    }

    fun takeMailto(expected: JSONObject): JSONObject? {
        if (readyLink.value !== expected || prefill !== expected) return null
        readyLink.value = null
        if (navigationPending || deferredNavigation.hasPending || route.isNotEmpty() || draft != null) return null
        prefill = null
        return expected
    }

    fun resumeMailbox() {
        if (navigationPending || deferredNavigation.hasPending || route.isNotEmpty() || draft != null ||
            polling || oauthLease != null) return
        prefill?.let { readyLink.value = it; return }
        if (links.isNotEmpty()) {
            val link = links.removeFirst()
            beginOperation(OperationKind.NAVIGATION)
            viewModelScope.launch {
                try {
                    val result = withContext(MailEngine.worker) { parseLink(link) }
                    prefill = result.optJSONObject("editor")
                    if (prefill == null) error(result.label("error").ifBlank { "Invalid mailto link." })
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error("Could not open mailto link.") }
                finally { finishOperation(drain = viewModelScope.coroutineContext[Job]?.isActive == true) }
            }
            return
        }
        val refresh = requestedRefresh ?: return
        requestedRefresh = null
        val current = scope(page.value)
        if (reading || searching || !refresh.sameFolder(current) ||
            !current.unified && !refresh.samePage(current)) return
        if (current.unified) showUnified(true) else send("refresh")
    }
    private val preferenceLock = kotlinx.coroutines.sync.Mutex()
    suspend fun synchronizePreferences(): Boolean {
        if (!preferenceLock.tryLock()) return false
        try {
            val owners = records.filterNot { it.has("pending") }.mapNotNull(::owner)
            if (owners.isEmpty()) return false
            val visibleBefore = owners.map { hiddenFolders(it.first, it.second) }
            val changed = withContext(MailEngine.worker) {
                val settings = vault.syncSettings() ?: return@withContext false
                if (settings.account.isBlank()||settings.local.isBlank()||settings.uncertain) return@withContext false
                val context = getApplication<Application>()
                val provider = AndroidCenteralProvider(context, settings.signer)
                val identity = CenteralReadClient(provider).discover()
                if(identity.account!=settings.account||identity.local!=settings.local) return@withContext false
                provider.syncPreferences(context,identity,owners,settings){vault.saveSyncSettings(settings)}
            }
            if (changed) {
                scheduleAutoRefresh()
                if (visibleBefore != owners.map { hiddenFolders(it.first, it.second) }) folderPreferencesChanged()
            }
            return changed
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return false // Retry on the next foreground check.
        } finally {
            preferenceLock.unlock()
        }
    }

    private val refreshSchedule = MailRefreshSchedule()
    fun scheduleAutoRefresh() {
        val snapshot = records
        viewModelScope.launch {
            val periods = withContext(Dispatchers.IO) {
                snapshot.filterNot { it.has("pending") }.mapNotNull { record ->
                    val id = owner(record) ?: return@mapNotNull null
                    id to MailAccountPreferences(getApplication<Application>(), id.first, id.second).refreshMinutes
                }.toMap()
            }
            if (records === snapshot) refreshSchedule.configure(periods)
        }
    }

    fun refreshIfDue() {
        if (navigationPending) return
        val due = refreshSchedule.due(android.os.SystemClock.elapsedRealtime())
        if (due.isEmpty()) return
        if (page.value.optBoolean("unified")) showUnified(true, due)
        else if (owner(active) in due) send("refresh")
    }

    private fun finishOperation(drain: Boolean = true) {
        if (operationKind.value == OperationKind.REFRESH && !refreshMutations.isEmpty) {
            val current = page.value
            if (!drain || !refreshMutations.authorize(scope(current),
                    refreshSelection.origin(current, current, routeEpoch), readerEpoch, liveMailbox(current))) {
                refreshMutations.clear()
                error("Queued mail actions not sent: refresh did not return the same live mailbox. Try again.")
            }
        } else if (!drain) refreshMutations.clear()
        if (operationKind.value == OperationKind.REFRESH)
            owner(active)?.let { refreshSchedule.checked(it, android.os.SystemClock.elapsedRealtime()) }
        runningTransfer?.let {
            transfers.remove(it)
            runningTransfer = null
            if (preview == null) backgroundPage = null
        }
        // A unified reader keeps its original merged order across account
        // changes. Its old rows still need the successful deletion masks.
        if (preview == null && loadingPreview == null && !(reading && fromUnified && readerOrigin != null))
            previewRemovals.clear()
        refreshHidden()
        mutationBusy.value = false
        operationKind.value = OperationKind.IDLE
        busy.value = false
        if (drain) drainNavigation()
        if (!drain || !navigationWaiting && !busy.value) pendingRead.value = null
    }
    private fun deferNavigation(label: String, execute: () -> Boolean) {
        // A new explicit navigation makes any not-yet-dispatched mailbox
        // mutation stale. Never perform a hidden action later just because
        // the old page remains visible while its network call drains.
        val cancelledMutations = !refreshMutations.isEmpty
        if (cancelledMutations) refreshMutations.clear()
        val obsolete = loadingPreview
        loadingPreview = null
        obsolete?.cancel()
        pendingRead.value = null
        deferredNavigation.offer(DeferredNavigation(label, execute))
        if (cancelledMutations) error("Earlier mail actions cancelled.")
    }
    private fun conflict() = error("Another mail operation is in progress. This action was not sent; try again when it finishes.")
    val events = Channel<JSONObject>(Channel.UNLIMITED)
    val accounts = MutableStateFlow<List<String>>(emptyList())
    data class AccountCount(val unread: Long? = null, val starred: Long? = null, val observedAtMillis: Long? = null)
    val accountCounts = MutableStateFlow<Map<Pair<String, String>, AccountCount>>(emptyMap())
    private val countFreshness = MailCountFreshness<Pair<String, String>>()
    private fun invalidateCounts(key: Pair<String, String>?) {
        if (key == null) return
        countFreshness.invalidate(key, accountCounts.value[key]?.observedAtMillis)
        accountCounts.value = accountCounts.value - key
    }
    fun countsForAccount(index: Int): AccountCount {
        if (index != records.size) {
            val record = records.getOrNull(index) ?: return AccountCount()
            if (record.has("pending")) return AccountCount()
            return owner(record)?.let { accountCounts.value[it] } ?: AccountCount()
        }
        // Unified is a sum of separately admitted account snapshots, not the
        // displayed merged page. Unknown child counts stay unknown.
        val ready = records.filterNot { it.has("pending") }
        if (ready.isEmpty()) return AccountCount()
        val counts = ready.map { owner(it)?.let(accountCounts.value::get) ?: AccountCount() }
        return AccountCount(exactMailCountSum(counts.map { it.unread }), exactMailCountSum(counts.map { it.starred }),
            counts.map { it.observedAtMillis }.takeIf { values -> values.none { it == null } }?.filterNotNull()?.minOrNull())
    }
    private fun adoptCounts(view: JSONObject, freshLive: Boolean = false) {
        fun exact(value: Any?): Long? = when (value) {
            is Long -> value.takeIf { it >= 0 }
            is Int -> value.toLong().takeIf { it >= 0 }
            else -> null
        }
        fun accept(identity: JSONObject?, receipt: JSONObject?) {
            val key = owner(identity) ?: return
            val data = receipt ?: return
            if (data.opt("scope") != "inbox-and-declared-starred") return
            val observed = exact(data.opt("observedAtMillis"))?.takeIf { it > 0 } ?: return
            val counts = AccountCount(exact(data.opt("unread")), exact(data.opt("starred")), observed)
            val previousAt = accountCounts.value[key]?.observedAtMillis
            if ((previousAt == null || observed >= previousAt) && countFreshness.admit(key, observed, freshLive))
                accountCounts.value = accountCounts.value + (key to counts)
        }
        if (view.optBoolean("unified")) {
            val entries = view.optJSONArray("accountCounts") ?: return
            for (i in 0 until entries.length()) entries.optJSONObject(i)?.let { entry ->
                accept(entry.optJSONObject("owner"), entry.optJSONObject("counts"))
            }
        } else accept(view.optJSONObject("draftOwner"), view.optJSONObject("accountCounts"))
    }
    private val vault = Credentials(app)
    private val directory = app.filesDir.absolutePath

    // Explicit future Centeral settings action only. No Provider connection
    // on app start, no permission prompt or credential/mail operation here.
    internal suspend fun discoverCenteralOwner(approvedSigner:String):CenteralOwner=withContext(Dispatchers.IO){
        CenteralReadClient(AndroidCenteralProvider(getApplication<Application>(),approvedSigner)).discover()
    }
    internal suspend fun centeralOwnDevices(approvedSigner:String,owner:CenteralOwner):List<CenteralDevice> =withContext(Dispatchers.IO){
        CenteralReadClient(AndroidCenteralProvider(getApplication<Application>(),approvedSigner)).bind(owner).devices()
    }
    internal suspend fun verifyCenteralOwnSession(approvedSigner:String,owner:CenteralOwner,session:String,
        remoteDevice:String,purpose:CenteralPurpose):CenteralOwnRoute=withContext(Dispatchers.IO){
        CenteralReadClient(AndroidCenteralProvider(getApplication<Application>(),approvedSigner)).bind(owner)
            .verifyOwnSession(session,remoteDevice,purpose)
    }

    private fun identity(record: JSONObject) = JSONObject()
        .put("host", record.getString("host")).put("user", record.getString("user"))

    private suspend fun cache(record: JSONObject? = null) = call(JSONObject()
        .put("action", "cache").put("path", directory).put("id", record?.let(::identity) ?: false))
    private var records = listOf<JSONObject>()
    private var active: JSONObject? = null
    private var polling = false
    private var oauthLease: OAuthLeaseRegistry.Lease? = null
    val signInInProgress get() = polling
    var reading = false
        set(value) { if (field != value) { field = value; ++readerEpoch } }
    var filter = ""
    var searching = false
    val activeHost get() = visibleAccount?.label("host").orEmpty()
    val activeOAuth get() = visibleAccount?.has("refresh") == true
    val activeUser get() = visibleAccount?.label("user").orEmpty()
    var draft: JSONObject? = null
    var draftAttachment: Pair<String, Deferred<JSONObject?>>? = null

    val localDraftBusy = MutableStateFlow(false)

    fun ownsLocalDraft(owner: JSONObject): Boolean {
        val active = page.value.optJSONObject("draftOwner") ?: return false
        return !page.value.optBoolean("unified") && active.optString("host") == owner.optString("host") &&
            active.optString("user") == owner.optString("user") && owner.optString("host").isNotEmpty()
    }

    val draftRevision = MutableStateFlow(0L)

    // The local reader's native client is thread-local. Binding an owner here
    // cannot replace the foreground mailbox or its attachment handles.
    suspend fun savedDrafts(view: JSONObject): List<SavedDraft> {
        val owners = if (view.optBoolean("unified")) records.filterNot { it.has("pending") }
            .mapNotNull { UnifiedMailboxRoute.owner(it) }.distinct()
        else listOfNotNull(UnifiedMailboxRoute.owner(view.optJSONObject("draftOwner")))
        if (!MailEngine.available || owners.isEmpty()) return emptyList()
        val drafts = withContext(CachedMailNavigation.dispatcher) {
            owners.flatMap { account ->
                val id = JSONObject().put("host", account.first).put("user", account.second)
                val bound = queryCache(JSONObject().put("action", "cache").put("id", id)
                    .put("path", directory).put("dataAnchor", directory).put("dataPath", directory))
                check(UnifiedMailboxRoute.owner(bound.optJSONObject("draftOwner")) == account)
                val request = JSONObject().put("action", "draft-list").put("owner", id)
                JSONObject(MailEngine.request(request.toString())).getJSONArray("drafts").objects()
                    .map { SavedDraft(account, it) }
            }.sortedByDescending { it.item.optLong("updated") }
        }
        return drafts.filter { UnifiedMailboxRoute.currentRecord(records, it.owner) != null }
    }

    fun openSavedDraft(view: JSONObject, entry: SavedDraft) {
        if (page.value !== view || draft != null || polling || reading || route.isNotEmpty()) return
        val login = UnifiedMailboxRoute.currentRecord(records, entry.owner) ?: return error("Draft account changed")
        if (navigationPending || deferredNavigation.hasPending) return conflict()
        val unified = view.optBoolean("unified")
        val id = JSONObject().put("host",entry.owner.first).put("user",entry.owner.second)
        if (!unified && !ownsLocalDraft(id)) return
        val epoch = routeEpoch
        beginOperation(OperationKind.NAVIGATION)
        viewModelScope.launch {
            try {
                if (unified) {
                    composeUnifiedFolder = UnifiedFolders.current(view)
                    val local = cache(login)
                    check(owner(local.optJSONObject("draftOwner")) == entry.owner && !local.has("error"))
                    active = login
                    fromUnified = false
                    readerOrigin = null
                    publishPage(local)
                }
                if (epoch != routeEpoch || preview != null || !ownsLocalDraft(id)) return@launch
                val result = localDraftRequest("draft-read", id, entry.item)
                val fields = result.getJSONObject("editor").put("localDraft",result.getJSONObject("draft"))
                    .put("localOwner",id).put("composeOwner",id).put("returnUnified",unified)
                    .put("composeFrom",login.optJSONObject("smtp")?.label("from"))
                if (epoch == routeEpoch && !reading && draft == null && preview == null && ownsLocalDraft(id))
                    events.send(JSONObject().put("editor", fields))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                draftRevision.value++
                error("Could not open this draft. Check Drafts again.")
                if (unified && preview == null && epoch == routeEpoch) publishPage(view)
            } finally { finishOperation() }
        }
    }

    private val draftCall: suspend (JSONObject) -> JSONObject = { request ->
        if (request.optString("action") == "draft-sync") passiveCall(request) else call(request)
    }
    private var pendingMirror: CompletableDeferred<Boolean>? = null

    fun flushDraftMirror() {
        pendingMirror?.complete(true)
        pendingMirror = null
    }

    suspend fun localDraftRequest(action: String, owner: JSONObject, receipt: JSONObject? = null,
                                  fields: JSONObject? = null): JSONObject {
        check(ownsLocalDraft(owner)) { "Draft account changed" }
        val request = JSONObject().put("action", action).put("owner", owner)
        receipt?.let { request.put("id", it.getString("id")).put("revision", it.getLong("revision")) }
        fields?.let { snapshot ->
            // Rotation can rebind model metadata while the worker serializes this request.
            request.put("changes", JSONObject().apply {
                snapshot.keys().forEach { key -> put(key, snapshot.get(key)) }
            })
            if (action == "draft-save" && receipt == null)
                request.put("createToken", snapshot.getString("localCreateToken"))
        }
        val result = draftCall(request)
        check(ownsLocalDraft(owner)) { "Draft account changed" }
        check(!result.has("error")) { result.optString("error", "Local drafts unavailable") }
        when (action) {
            "draft-list" -> check(result.optJSONArray("drafts") != null)
            "draft-read" -> {
                val opened = result.getJSONObject("draft")
                check(opened.getString("id") == receipt?.getString("id") && opened.getLong("revision") > 0)
                check(result.optJSONObject("editor") != null)
            }
            "draft-save" -> {
                val saved = result.getJSONObject("draft")
                val revision = saved.getLong("revision")
                val old = receipt?.getLong("revision")
                check(saved.getString("id").isNotEmpty() &&
                    (receipt == null && revision == 1L ||
                     receipt != null && saved.getString("id") == receipt.getString("id") &&
                     (result.optBoolean("unchanged") && revision == old ||
                      !result.optBoolean("unchanged") && old != null && old < Long.MAX_VALUE && revision == old + 1)))
                check(result.optString("durability") in listOf("synced","platform-limited"))
                if (fields?.optBoolean("uncertain") == true) check(saved.optBoolean("uncertain"))
            }
            "draft-delete" -> check(result.optBoolean("deleted"))
        }
        if (action == "draft-save" || action == "draft-delete") draftRevision.value++
        val mirror = when (action) {
            "draft-save" -> result.getJSONObject("draft").takeUnless { it.optBoolean("uncertain") }
            "draft-delete" -> receipt
            else -> null
        }
        if (mirror != null) {
            val requestOwner = identity(owner)
            val sync = JSONObject().put("action", "draft-sync").put("owner", requestOwner).put("draftId", mirror.getString("id"))
            pendingMirror?.complete(false)
            val pending = if (autosaving) CompletableDeferred<Boolean>() else null
            pendingMirror = pending
            viewModelScope.launch {
                if (pending != null) {
                    if (withTimeoutOrNull(3000) { pending.await() } == false) return@launch
                    if (pendingMirror === pending) pendingMirror = null
                } else kotlinx.coroutines.yield()
                if (navigationPending || !ownsLocalDraft(requestOwner)) return@launch
                try {
                    val reply = draftCall(sync)
                    if (reply.optBoolean("draftSynced")) draftRevision.value++
                    if (action == "draft-save" && !result.optBoolean("unchanged") && result.optString("durability") == "synced" &&
                        draft == null && ownsLocalDraft(requestOwner) && reply.has("draftSynced"))
                        events.trySend(reply)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* The next live refresh retries committed drafts. */ }
            }
        }
        return result
    }

    fun runLocalDraft(action: String, owner: JSONObject, receipt: JSONObject? = null,
                      fields: JSONObject? = null, sent: Boolean = false, done: (Result<JSONObject>) -> Unit): Boolean {
        if (localDraftBusy.value || busy.value && !sent || !ownsLocalDraft(owner)) return false
        localDraftBusy.value = true
        viewModelScope.launch {
            val result = try {
                // SMTP acceptance can arrive before the submit operation releases the worker.
                if (sent) busy.first { !it }
                Result.success(localDraftRequest(action, owner, receipt, fields))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            } finally { localDraftBusy.value = false }
            try { done(result) } finally { drainNavigation() }
        }
        return true
    }

    var autosaving = false
        private set
    private var queuedDraft: JSONObject? = null

    // Only the newest pending edit matters. Every write must use the revision
    // returned by the previous write, including across activity recreation.
    fun autosaveDraft(owner: JSONObject, snapshot: JSONObject) {
        val token = snapshot.getString("localCreateToken")
        fun retained() = draft?.takeIf { it.optString("localCreateToken") == token }
        if (localDraftBusy.value && !autosaving || !ownsLocalDraft(owner) || retained() == null) return
        draft = snapshot
        queuedDraft = snapshot
        if (autosaving) return
        autosaving = true
        localDraftBusy.value = true
        viewModelScope.launch {
            try {
                busy.first { !it }
                while (true) {
                    val fields = queuedDraft ?: break
                    queuedDraft = null
                    val current = retained() ?: break
                    val old = current.optJSONObject("localDraft")
                    try {
                        val result = localDraftRequest("draft-save", owner, old, fields)
                        val latest = retained() ?: break
                        latest.put("localDraft", result.getJSONObject("draft")).put("localSaveUncertain", false)
                        if (latest === fields) latest.put("draftEdited", false)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        val latest = retained() ?: break
                        if (old == null) latest.put("localSaveUncertain", true)
                        if (queuedDraft == null)
                            events.trySend(JSONObject().put("error", "Could not save your edits. Check Drafts."))
                    }
                }
            } finally {
                queuedDraft = null
                autosaving = false
                localDraftBusy.value = false
                drainNavigation()
            }
        }
    }

    val documentPicker = smallthingz.ui.components.NativeOneShotOwner<MailDocumentRequest>("mymail-document")

    fun captureReaderDocument(source: JSONObject): ReaderDocumentOwner? =
        if (reading && draft == null && page.value === source)
            ReaderDocumentOwner(source, routeEpoch, readerEpoch, activeHost to activeUser) else null

    fun ownsReaderDocument(owner: ReaderDocumentOwner): Boolean =
        reading && draft == null && page.value === owner.page && routeEpoch == owner.routeEpoch &&
            readerEpoch == owner.readerEpoch && owner.account == (activeHost to activeUser)

    suspend fun attachment(part: JSONObject): ByteArray = withContext(MailEngine.worker) {
        val id = part.getLong("id")
        val expected = part.getLong("size")
        require(expected in 0..Int.MAX_VALUE.toLong())
        checkNotNull(MailEngine.attachmentBytes(id, expected)) {
            "Attachment unavailable. Reopen the message."
        }.also { check(it.size.toLong() == expected) }
    }
    var accountEntry: AccountEntry? = null
    var route = ""
        set(value) {
            if (field == value) return
            field = value
            ++routeEpoch
            pendingRead.value?.let { cancelOpening(it.generation) }
        }
    var started = false

    private val preference = app.getSharedPreferences("navigation", 0)
    private var fromUnified = false
    private var readerOrigin: JSONObject? = null

    fun listPage(): JSONObject = if (reading && fromUnified) readerOrigin ?: page.value else page.value

    /** Locate the reader in the displayed order, including Unified rows with equal UIDs. */
    fun readerRow(visible: List<JSONObject>): JSONObject? {
        val view = page.value
        val current = view.optJSONArray("rows")?.optJSONObject(view.optInt("selected", -1)) ?: return null
        if (!reading || !fromUnified) return current.takeIf { visible.contains(it) }
        val origin = readerOrigin ?: return null
        val account = UnifiedMailboxRoute.owner(view.optJSONObject("draftOwner")) ?: return null
        val source = UnifiedMailboxRoute.source(origin, account) ?: return null
        if (source.folderKey != UnifiedMailboxRoute.folderKey(view) ||
            UnifiedMailboxRoute.currentRecord(records, account) == null) return null
        return visible.singleOrNull { it.optInt("accountIndex", -1) == source.index &&
            it.opt("key") == current.opt("key") && it.optInt("folder", -1) == source.value.optInt("folder", -1) }
    }

    // Swipes never navigate the mailbox or access its selected original.
    suspend fun peekMessage(row: JSONObject): JSONObject? {
        val reader = page.value
        val view = listPage()
        val epoch = readerEpoch
        val routeToken = routeEpoch
        val index = row.optInt("id", -1)
        val target = CachedMailNavigation.reader(view, index) ?: return null
        val owner = target.owner ?: return null
        val record = UnifiedMailboxRoute.currentRecord(records, owner) ?: return null
        val key = target.key?.takeIf { it.startsWith("imap:") } ?: return null
        val folder = target.folder ?: return null
        val number = if (target.route == null) view.optInt("number", 1) else 1
        val accountIndex = target.route?.source?.index ?: -1
        fun current(): Boolean {
            if (!reading || page.value !== reader || listPage() !== view || epoch != readerEpoch ||
                routeEpoch != routeToken || draft != null || route.isNotEmpty() ||
                view.optJSONArray("rows")?.optJSONObject(index) !== row ||
                UnifiedMailboxRoute.currentRecord(records, owner) !== record ||
                (accountIndex to key) in hiddenFor(view)) return false
            val latest = CachedMailNavigation.reader(view, index) ?: return false
            return latest.owner == owner && latest.key == key && latest.folder == folder &&
                (latest.route?.source?.index ?: -1) == accountIndex &&
                (latest.route != null || view.optInt("number", 1) == number)
        }
        if (!current()) return null
        val input = JSONObject().put("action", "cache-peek").put("path", directory)
            .put("owner", JSONObject().put("host", owner.first).put("user", owner.second))
            .put("folderKey", folder).put("key", key).put("number", number)
        val result = try {
            withContext(CachedMailNavigation.dispatcher) { queryCache(input) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return null }
        if (!current() || UnifiedMailboxRoute.owner(result.optJSONObject("owner"), canonical = true) != owner ||
            result.opt("folderKey") != folder || result.opt("key") != key || result.opt("number") != number) return null
        val body = result.opt("body") as? String ?: return null
        return JSONObject().put("body", body)
    }

    // Presentation only. A pending envelope never grants body, attachment or mutation access.
    private var readGeneration = 0L
    private val pendingRead = MutableStateFlow<PendingMailRead?>(null)
    internal val openingRow: kotlinx.coroutines.flow.StateFlow<PendingMailRead?> = pendingRead

    private fun startRead(row: JSONObject): PendingMailRead {
        val intent = PendingMailRead(++readGeneration, row.getString("key"), row.label("subject"),
            row.label("sender"), row.label("preview").take(256), row.optInt("accountIndex", -1), row.optInt("id", -1))
        pendingRead.value = intent
        return intent
    }

    internal fun cancelOpening(generation: Long): Boolean {
        if (openingRow.value?.generation != generation) return false
        pendingRead.value = null
        deferredNavigation.take()
        val obsolete = loadingPreview
        loadingPreview = null
        obsolete?.cancel()
        drainNavigation()
        return true
    }

    fun openRow(view: JSONObject, row: JSONObject) {
        if (view !== listPage() || view.optJSONArray("rows")?.optJSONObject(row.optInt("id", -1)) !== row) return
        val pending = openingRow.value
        if (pending != null && pending.rowId == row.optInt("id") && pending.key == row.optString("key") &&
            pending.accountIndex == row.optInt("accountIndex", -1)) return
        send("read", row.getInt("id"), origin = view.takeIf { it !== page.value })
    }

    private suspend fun merged(folder: String): JSONObject {
        val result = call(UnifiedFolders.request(directory, accountIds(), folder))
        if (result.optString("error") == "Folder no longer available" && folder != UnifiedFolders.INBOX)
            return merged(UnifiedFolders.INBOX)
        check(UnifiedFolders.matches(result, folder))
        return result
    }

    fun unified() = openUnified(UnifiedFolders.INBOX, fillMissing = true)

    fun unifiedFolder(view: JSONObject, index: Int) {
        if (view !== page.value || reading) return
        val folder = UnifiedFolders.choice(view, index) ?: return error("Folder changed. Open the list again.")
        if (folder != UnifiedFolders.current(view)) openUnified(folder, fillMissing = true)
    }

    private fun openUnified(folder: String, fillMissing: Boolean = false) {
        if (!navigationPending) return showUnified(false, folder = folder, fillMissing = fillMissing)
        val epoch = routeEpoch
        deferNavigation("Unified folder") {
            if (epoch != routeEpoch) false else { showUnified(false, folder = folder, fillMissing = fillMissing); true }
        }
        openPreview(CachedMailNavigation(null, folder, fillMissing = fillMissing))
        drainNavigation()
    }

    // A queued arrow or a late cache lookup must not reopen the reader after Back.
    fun leaveReader() {
        pendingRead.value?.let { cancelOpening(it.generation) }
        if (!reading && !fromUnified) return
        val pending = loadingPreview
        loadingPreview = null
        pending?.cancel()
        deferredNavigation.take()
        reading = false
        if (!fromUnified) {
            drainNavigation()
            return
        }
        val origin = readerOrigin
        val folder = UnifiedFolders.current(origin)
        fromUnified = false
        readerOrigin = null
        if (origin == null || !UnifiedFolders.matches(origin, folder) ||
            !UnifiedMailboxRoute.ownersCurrent(origin, records)) {
            openUnified(folder)
            return
        }
        // Redisplay the list already behind the gesture. Keep background replies
        // private until the worker adopts this folder and reconciles its rows.
        if (preview == null) backgroundPage = page.value
        preview = CachedMailNavigation(null, folder)
        page.value = origin
        refreshHidden()
        drainNavigation()
    }

    private fun fetchMissing(view: JSONObject) {
        if (page.value !== view || navigationPending || route.isNotEmpty() || reading || draft != null) return
        val missing = UnifiedFolders.missing(view)
        if (missing.isNotEmpty()) showUnified(true, missing)
    }

    private fun showUnified(sync: Boolean, due: Set<Pair<String, String>>? = null,
                            folder: String = UnifiedFolders.current(page.value), fillMissing: Boolean = false) {
        if (sync && navigationPending) return
        beginOperation(if (sync) OperationKind.REFRESH else OperationKind.NAVIGATION)
        viewModelScope.launch {
            var opened: JSONObject? = null
            try {
                reading = false
                fromUnified = false
                active = null
                if (!sync) {
                    val local = merged(folder)
                    if (preview == null && folder != UnifiedFolders.current(page.value)) filter = ""
                    publishPage(local)
                    opened = local
                }
                preference.edit().putBoolean("unified", true).apply()
                if (sync) for (record in records) {
                    val id = owner(record) ?: continue
                    if (record.has("pending") || due != null && id !in due) continue
                    refreshSchedule.checked(id, android.os.SystemClock.elapsedRealtime())
                    cache(record)
                    val lease = AtomicReference<NativeMailboxEpoch.Lease?>()
                    val result = call(JSONObject().put("action", if (record.has("refresh")) "restore" else "connect")
                        .put("id", record), routeLease = lease)
                    if (!result.optBoolean("live") || owner(result.optJSONObject("draftOwner")) != id) {
                        error(result.label("error").ifEmpty { "Could not sync account" })
                        continue
                    }
                    active = record
                    try { renewCredentials(lease) } finally { active = null }
                    val index = UnifiedFolders.index(result, folder) ?: continue
                    if (!UnifiedFolders.visible(result.getJSONArray("folders").getJSONObject(index),
                            hiddenFolders(id.first, id.second))) continue
                    val selected = if (index == result.optInt("folder", -1)) result else
                        call(JSONObject().put("action", "folder").put("id", index), routeLease = lease, requireLease = true)
                    if (!selected.optBoolean("live") || owner(selected.optJSONObject("draftOwner")) != id ||
                        selected.optInt("folder", -1) != index || UnifiedFolders.index(selected, folder) != index) {
                        error(selected.label("error").ifEmpty { "Could not sync folder" })
                        continue
                    }
                    val current = merged(folder)
                    publishPage(current)
                    val warmed = call(JSONObject().put("action", "warm"), routeLease = lease, requireLease = true)
                    // Show this account's previews before waiting for the next provider.
                    if (!reading && preview == null && page.value === current)
                        publishPage(fillMailPreviews(current, id, warmed))
                    if (selected.optBoolean("older") || warmed.optBoolean("largePending")) {
                        val history = call(JSONObject().put("action", "history-start"), routeLease = lease, requireLease = true)
                        if (!history.has("error")) downloadHistory(identity(record), if (warmed.optBoolean("largePending")) 1 else 2)
                    }
                }
                if (sync) publishPage(merged(folder))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error("Could not load unified folder") }
            finally { finishOperation() }
            if (fillMissing) opened?.let(::fetchMissing)
        }
    }

    private var composeUnifiedFolder = UnifiedFolders.INBOX

    fun finishUnifiedCompose() {
        viewModelScope.launch {
            busy.first { !it }
            if (draft == null && preference.getBoolean("unified", false)) openUnified(composeUnifiedFolder)
        }
    }

    fun composeFrom(index: Int?, open: (JSONObject) -> Unit) {
        if (preview != null || loadingPreview != null || draft != null || localDraftBusy.value || busy.value && operationKind.value != OperationKind.REFRESH && runningTransfer == null)
            return conflict()
        if (page.value.optBoolean("unified") != (index != null)) return
        if (index == null) {
            deferredNavigation.take()
            return open(JSONObject())
        }
        val record = records.getOrNull(index) ?: return
        if (record.has("pending")) return signIn(index)
        val target = owner(record) ?: return
        val local = JSONObject().put("host", target.first).put("user", target.second)
        composeUnifiedFolder = UnifiedFolders.current(page.value)
        open(JSONObject().put("returnUnified", true).put("composeOwner", identity(record))
            .put("localOwner", local).put("composeFrom", record.optJSONObject("smtp")?.label("from")))
        val token = draft?.getString("localCreateToken") ?: return
        // Refresh can rotate credentials. Resolve the chosen identity again after it finishes.
        deferNavigation("Sending account") {
            val login = records.singleOrNull { owner(it) == target && !it.has("pending") }
            if (draft?.optString("localCreateToken") != token) true
            else if (login == null || !page.value.optBoolean("unified")) false
            else {
                send("cache", login, changes = JSONObject().put("compose", true))
                true
            }
        }
        drainNavigation()
    }

    private fun canRestoreInbox() = preview == null && loadingPreview == null &&
        !deferredNavigation.hasPending && !reading && route.isEmpty() && draft == null

    // Publish local mail before provider discovery. A cache miss must never skip sync.
    internal suspend fun restoreCachedInbox(local: List<JSONObject>): Boolean {
        if (local.none { !it.has("pending") } || !canRestoreInbox()) return false
        val ids = accountIds(local)
        val inbox = try {
            withContext(CachedMailNavigation.dispatcher) {
                CachedMailNavigation(null).open(directory, ids, false) { queryCache(it) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null } ?: return false
        if (!canRestoreInbox()) return false
        update(local)
        adoptCounts(inbox)
        publishPage(inbox)
        preference.edit().putBoolean("unified", true).apply()
        return true
    }

    // The vault is independent of the native mail engine. An unavailable
    // engine must not hide its typed recovery route or mistake opaque data
    // for an empty first installation.
    private fun startupVault(): List<JSONObject> = vault.accounts().also { vault.syncSettings() }

    private fun reportStartupVaultFailure(failure: Throwable) {
        if (failure is VaultUnavailable) {
            vaultUnavailable.value = failure.failure
            error(failure.failure.notice + " Restore a credential backup in Settings.")
        } else error("Could not initialize mail storage.")
    }

    private fun localStartupVaultFailed(failure: Throwable) {
        reportStartupVaultFailure(if (failure is VaultUnavailable) failure else VaultUnavailable(VaultFailure.STORAGE))
        localVaultChecked.value = true
    }

    fun start(link: String?) {
        if (started) return
        started = true
        if (!MailEngine.available) {
            viewModelScope.launch {
                try {
                    withContext(MailEngine.worker) { startupVault() }
                    localVaultChecked.value = true
                    error("Mail engine unavailable. Install the build for this device.")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { localStartupVaultFailed(failure) }
            }
            return
        }
        if (link != null) links.addLast(link)
        viewModelScope.launch {
            beginOperation(OperationKind.NAVIGATION)
            var ready = -1
            var prepared = false
            var retryCredentialSync = false
            var displayed: List<String>? = null
            try {
                runCatching { withContext(MailEngine.worker) { startupVault().let { local ->
                // Finish only the short local credential probe before any
                // provider I/O. Existing worker/route ownership is unchanged.
                withContext(Dispatchers.Main.immediate) {
                    localVaultChecked.value = true
                    if (link == null && restoreCachedInbox(local)) displayed = accounts.value
                }
                val current = try {
                    automaticSyncSettings(local)?.let { settings ->
                        syncOnWorker(settings, local, publish = true, register = true, includeLocal = true)
                    } ?: if (link != null) automaticInitialRestore(local) else null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: VaultUnavailable) { throw failure }
                catch (failure: Exception) {
                    val kind=credentialFailureKind(failure)
                    retryCredentialSync=kind==CenteralFailureKind.Unavailable && vault.syncSettings() != null
                    recordCredentialSyncFailure(failure)
                    android.util.Log.w("MyMail", "MySync credential sync pending: $kind")
                    null
                } ?: local
                val hint = getApplication<Application>().noBackupFilesDir.resolve("pending-microsoft")
                if (!hint.isFile || hint.length() > 320) return@let current
                val address = hint.readText().trim()
                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) return@let current
                val updated = if (current.any { it.label("user").equals(address, true) }) current else
                    current + JSONObject().put("user", address).put("host", "outlook.office365.com").put("pending", "microsoft")
                commitAccountsOnWorker(updated)
                app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), updated)
                hint.delete()
                updated
            } } }
                    .onSuccess { update(it) }
                    .onFailure {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        if (!localVaultChecked.value) localStartupVaultFailed(it) else reportStartupVaultFailure(it)
                        return@launch
                    }
                ready = records.indexOfFirst { !it.has("pending") }
                if (ready < 0 || link != null) cache()
                prepared = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error("Could not initialize mail storage") }
            finally { finishOperation(drain = false) }
            if (prepared && link == null && ready >= 0 && displayed != accounts.value && canRestoreInbox()) unified()
            drainNavigation()
            if (retryCredentialSync) scheduleCredentialSyncRetry()
            if (prepared && link == null && records.isEmpty()) launchInitialRestore()
        }
    }

    private fun update(items: List<JSONObject>) {
        if (items.isNotEmpty()) initialRestoreRetry.retire()
        val selectedSettings = settingsOwnerAt(settingsIndex)
        records = items
        if (settingsIndex >= 0) selectSettingsAccount(selectedSettings)
        scheduleAutoRefresh()
        val owners = items.mapNotNull { owner(it) }.toSet()
        countFreshness.retainOwners(owners)
        accountCounts.value = accountCounts.value.filterKeys { it in owners }
        accounts.value = items.map { it.getString("user") + " · " + if (it.has("pending")) "Sign in" else it.getString("host") }
    }

    fun signIn(index: Int) {
        vaultUnavailable.value?.let { error(it.notice); return }
        val item = records.getOrNull(index) ?: return
        if (item.has("pending")) send("oauth", identity(item).put("provider", item.getString("pending")))
        else send("cache", item)
    }

    fun forget(index: Int) {
        vaultUnavailable.value?.let { error(it.notice); return }
        if (mailBusy()) { conflict(); return }
        val record = records.getOrNull(index) ?: return
        val remaining = records.filterIndexed { i, _ -> i != index }
        beginOperation(OperationKind.MUTATION)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.smallthingz.bettermail.mcp.McpAccountDirectory.retire(getApplication<Application>(), record)
                }
                val result = call(JSONObject().put("action", "forget-cache").put("id", identity(record)))
                check(!result.has("error"))
                if (record === active) {
                    active = null
                    reading = false
                    publishPage(JSONObject())
                }
                withContext(MailEngine.worker) {
                    commitAccountsOnWorker(remaining)
                    MailAccountPreferences(getApplication<Application>(), record.getString("host"), record.getString("user")).clear()
                    app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), remaining)
                }
                update(remaining)
                val current = backgroundPage ?: page.value
                if (current.optBoolean("unified")) publishPage(merged(UnifiedFolders.current(current)))
            } catch (_: Exception) { error("Could not forget account") }
            finally { finishOperation() }
        }
    }

    fun error(message: String) { events.trySend(JSONObject().put("error", message)) }
    fun stopPolling() {
        polling = false
        oauthLease?.let {
            if (OAuthForeground.leases.isCommitted(it)) {
                error("Sign-in already completed. Finishing account setup.")
            } else OAuthForeground.cancel(getApplication<Application>(), it)
        }
    }
    fun stopPolling(id: String) {
        if (oauthLease?.id == id) stopPolling()
    }
    override fun onCleared() {
        polling = false
        oauthLease?.let { OAuthForeground.cancel(getApplication<Application>(), it) }
        super.onCleared()
    }
    var settingsIndex = -1
    fun settingsOwnerAt(index: Int) = owner(records.getOrNull(index))

    // Keep only a unique account identity across roster changes. Pending
    // accounts can have identical display labels while using different hosts.
    fun selectSettingsAccount(wanted: Pair<String, String>?): Boolean {
        settingsIndex = if (wanted == null) -1 else records.indices.singleOrNull { settingsOwnerAt(it) == wanted } ?: -1
        return settingsIndex >= 0
    }

    class AccountSettings(private val record: JSONObject) {
        val user = record.getString("user")
        val host = record.getString("host")
        val automatic = record.has("refresh")
        val pending = record.has("pending")
        private val smtp = record.optJSONObject("smtp")?.takeUnless { automatic || pending }
        val smtpHost = smtp?.label("host").orEmpty()
        val smtpUser = smtp?.label("user").orEmpty().ifBlank { user }
        val from = smtp?.label("from").orEmpty().ifBlank { user.takeIf { '@' in it }.orEmpty() }
        fun owns(current: JSONObject?) = current != null && current === record && current.label("host") == host &&
            current.label("user") == user && current.has("refresh") == automatic && current.has("pending") == pending &&
            (automatic || pending || current.optJSONObject("smtp") === smtp)
        fun canKeepPassword(server: String, username: String) = smtp != null &&
            server == smtp.label("host") && username == smtp.label("user") && smtp.label("password").isNotEmpty()
    }
    fun settingsAccount() = records.getOrNull(settingsIndex)?.let(::AccountSettings)
    fun settingsCurrent(account: AccountSettings) = account.owns(records.getOrNull(settingsIndex))

    fun saveIncoming(account: AccountSettings, password: String) {
        val current = records.getOrNull(settingsIndex) ?: return
        if (!account.owns(current) || account.automatic || account.pending || password.isBlank()) return
        // Both fields identify the existing mailbox. Neither comes from the editable form.
        send("connect", JSONObject(current.toString()).put("password", password))
    }

    fun saveOutgoing(account: AccountSettings, settings: JSONObject) {
        val current = records.getOrNull(settingsIndex) ?: return
        if (!account.owns(current) || account.automatic || account.pending) return
        if (mailBusy()) { conflict(); return }
        val smtp = JSONObject(settings.toString())
        if (smtp.label("password").isEmpty()) {
            if (!account.canKeepPassword(smtp.label("host"), smtp.label("user"))) return
            smtp.put("password", current.getJSONObject("smtp").getString("password"))
        }
        val updated = JSONObject(current.toString()).put("smtp", smtp)
        beginOperation(OperationKind.MUTATION)
        viewModelScope.launch {
            try {
                val next = records.map { if (it === current) updated else it }
                withContext(MailEngine.worker) {
                    commitAccountsOnWorker(next)
                    app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), next)
                }
                if (active === current) active = updated
                update(next)
            } catch (_: Exception) { error("Could not save outgoing server") }
            finally { finishOperation() }
        }
    }
    fun outgoing() = active?.optJSONObject("smtp")

    private fun owner(record: JSONObject?): Pair<String, String>? {
        val value = record ?: return null
        val host = (value.opt("host") as? String)?.trim() ?: return null
        val user = (value.opt("user") as? String)?.trim() ?: return null
        return if (host.isNotEmpty() && user.isNotEmpty()) host.lowercase(java.util.Locale.ROOT) to user else null
    }
    private fun scope(view: JSONObject): MailNavigationScope {
        val folder = view.optJSONArray("folders")?.optJSONObject(view.optInt("folder", -1))
        return MailNavigationScope(routeEpoch, owner(view.optJSONObject("draftOwner")), view.optBoolean("unified"),
            folder?.takeIf { it.has("key") && !it.isNull("key") }?.optString("key"),
            view.optLong("number", -1).takeIf { it > 0 }, view)
    }
    private fun uniqueIndex(rows: org.json.JSONArray?, matches: (JSONObject) -> Boolean): Int? {
        if (rows == null) return null
        var found = -1
        for (i in 0 until rows.length()) if (rows.optJSONObject(i)?.let(matches) == true) {
            if (found != -1) return null
            found = i
        }
        return found.takeIf { it >= 0 }
    }
    private fun queueNavigation(action: String, id: Any?, path: String?, changes: JSONObject?): Boolean {
        // Only the existing read/navigation actions below are eligible. No
        // delayed arbitrary JSON, account secrets, flag toggle, copy/delete,
        // send, auth or compose request can become a deferred command.
        if (path != null || changes != null) return false
        val current = page.value
        val expected = scope(current)
        when (action) {
            "cache" -> {
                val target = owner(id as? JSONObject) ?: return false
                deferNavigation("Account") {
                    val record = records.singleOrNull { owner(it) == target && !it.has("pending") }
                    if (routeEpoch != expected.routeEpoch || record == null) false
                    else { send("cache", record); true }
                }
            }
            "folder" -> {
                val target = current.optJSONArray("folders")?.optJSONObject(id as? Int ?: -1) ?: return false
                if (!target.has("key") || target.isNull("key")) return false
                val key = target.getString("key")
                deferNavigation("Folder") {
                    val next = page.value
                    val index = uniqueIndex(next.optJSONArray("folders")) { it.has("key") && !it.isNull("key") && it.optString("key") == key }
                    if (!expected.sameMailbox(scope(next)) || index == null) false
                    else { send("folder", index); true }
                }
            }
            "older", "newer", "refresh" -> {
                deferNavigation(if (action == "refresh") "Refresh" else "Message page") {
                    val next = page.value
                    if (!expected.samePage(scope(next)) || (action != "refresh" && !next.optBoolean(action))) false
                    else { send(action); true }
                }
            }
            "read" -> {
                val row = current.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1) ?: return false
                if (!row.has("key") || row.isNull("key")) return false
                val key = row.getString("key")
                val unifiedRow = if (expected.unified) UnifiedMailboxRoute.row(current,row) ?: return false else null
                if (unifiedRow != null && UnifiedMailboxRoute.currentRecord(records,unifiedRow.owner) == null) return false
                deferNavigation("Message") {
                    val next = page.value
                    val index = if (unifiedRow != null) {
                        if (UnifiedMailboxRoute.currentRecord(records,unifiedRow.owner) == null) null
                        else UnifiedMailboxRoute.find(next,unifiedRow)
                    } else uniqueIndex(next.optJSONArray("rows")) { candidate ->
                        candidate.has("key") && !candidate.isNull("key") && candidate.optString("key") == key
                    }
                    if (unifiedRow != null && reading && fromUnified && readerOrigin === current &&
                        routeEpoch == expected.routeEpoch && UnifiedMailboxRoute.currentRecord(records, unifiedRow.owner) != null) {
                        send("read", unifiedRow.rowId, origin = current)
                        true
                    } else if (!expected.sameFolder(scope(next)) || index == null) false
                    else { send("read", index); true }
                }
            }
            else -> return false
        }
        return true
    }

    private fun liveMailbox(view: JSONObject): Boolean =
        !reading && !view.optBoolean("unified") && view.optBoolean("live") && !view.optBoolean("cached")

    private fun keys(view: JSONObject, name: String): List<String?> =
        view.optJSONArray(name)?.let { values ->
            List(values.length()) { i -> (values.optJSONObject(i)?.opt("key") as? String)?.takeIf(String::isNotEmpty) }
        }.orEmpty()
    private fun messageKeys(view: JSONObject) = keys(view, "rows")
    private fun folderKeys(view: JSONObject) = keys(view, "folders")

    private fun queueRefreshMutation(action: String, id: Any?, path: String?, changes: JSONObject?): Boolean {
        if (preview != null || operationKind.value != OperationKind.REFRESH || localDraftBusy.value || deferredNavigation.hasPending) return false
        val current = page.value
        if (!liveMailbox(current)) return false
        var folders = emptyList<String?>()
        val mutation = when (action) {
            "star", "seen" -> {
                if (path != null || changes != null) return false
                val row = current.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1) ?: return false
                val key = row.opt("key") as? String ?: return false
                val desired = if (action == "star") {
                    if (row.optBoolean("star")) RefreshMutation.UNSTAR else RefreshMutation.STAR
                } else {
                    if (row.optBoolean("read")) RefreshMutation.UNREAD else RefreshMutation.READ
                }
                QueuedMailboxMutation(desired, listOf(key), null)
            }
            "batch" -> {
                val operation = RefreshMutation.parse(path) ?: return false
                val items = id as? JSONArray ?: return false
                if (changes?.keys()?.asSequence()?.any { it != "destination" && it != "next" } == true ||
                    (changes != null && changes.has("next") && !changes.isNull("next"))) return false
                val selected = List(items.length()) { i -> items.opt(i) as? String ?: return false }
                val target = if (operation.needsTarget) {
                    val index = changes?.opt("destination") as? Int ?: return false
                    if (index == current.optInt("folder", -1)) return false
                    folders = folderKeys(current)
                    folders.getOrNull(index) ?: return false
                } else {
                    if (changes != null && changes.has("destination") && !changes.isNull("destination")) return false
                    null
                }
                QueuedMailboxMutation(operation, selected, target)
            }
            else -> return false
        }
        if (mutation.resolve(messageKeys(current), folders, current.optBoolean("trash")) == null ||
            !refreshMutations.offer(scope(current), readerEpoch, mutation)) return false
        return true
    }

    fun send(action: String, id: Any? = null, path: String? = null, changes: JSONObject? = null, origin: JSONObject? = null) {
        vaultUnavailable.value?.let { error(it.notice); return }
        if (action == "refresh" && navigationPending) return requestRefresh()
        if (action == "read" || action == "star" || action == "seen") {
            val view = origin ?: page.value
            val row = view.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1) ?: return
            if ((row.optInt("accountIndex", -1) to row.optString("key")) in hiddenFor(view)) return
        }
        if (navigationPending && path == null && changes == null && (action == "cache" || action == "read")) {
            val view = origin ?: page.value
            val target = if (action == "read") CachedMailNavigation.reader(view, id as? Int ?: -1)
                else UnifiedMailboxRoute.owner(id as? JSONObject)?.let { CachedMailNavigation(it) }
            if (origin != null && action == "read") {
                val epoch = readerEpoch
                deferNavigation("Message") {
                    if (epoch != readerEpoch || origin !== readerOrigin) false
                    else { send("read", id, origin = origin); true }
                }
            } else if (!queueNavigation(action, id, path, changes)) return conflict()
            if (action == "read") startRead(view.getJSONArray("rows").getJSONObject(id as Int))
            if (target != null) openPreview(target, view)
            drainNavigation()
            return
        }
        if (navigationPending && action in listOf("folder", "older", "newer")) {
            if (!queueNavigation(action, id, path, changes)) return conflict()
            if (action == "folder") {
                val view = page.value
                val account = owner(view.optJSONObject("draftOwner"))
                val key = view.optJSONArray("folders")?.optJSONObject(id as? Int ?: -1)?.opt("key") as? String
                if (account != null && !key.isNullOrEmpty()) openPreview(CachedMailNavigation(account, key))
            }
            drainNavigation()
            return
        }
        if (!MailEngine.available) return error("Mail engine unavailable")
        if (mailBusy() || (preview != null || loadingPreview != null) && action != "batch") {
            if (queueRefreshMutation(action, id, path, changes)) return
            if (action == "star" || action == "seen") {
                val view = page.value
                val row = view.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1) ?: return
                val operation = if (action == "star") {
                    if (row.optBoolean("star")) "unstar" else "star"
                } else if (row.optBoolean("read")) "unread" else "read"
                if (transfer(view, listOf(row), operation, null) == null) conflict()
            } else if (!queueNavigation(action, id, path, changes)) conflict()
            return
        }
        val current = origin ?: page.value
        val unifiedCompose = current.optBoolean("unified") && action == "cache" && changes?.optBoolean("compose") == true
        val routed = current.optBoolean("unified") && action in listOf("read", "seen", "star", "batch")
        val unifiedRoute = if (routed) {
            val route = if (action == "batch") UnifiedMailboxRoute.batch(current,changes?.opt("unifiedIds"),id,changes?.opt("destination"))
            else (id as? Int)?.let { current.optJSONArray("rows")?.optJSONObject(it) }
                ?.let { UnifiedMailboxRoute.capture(current,listOf(it)) }
            if (route == null || action == "batch" && path in listOf("move","copy") && route.destination == null ||
                UnifiedMailboxRoute.currentRecord(records,route.source.owner) == null)
                return error("Message or account changed. Refresh the mailbox.")
            route
        } else null
        val routeLease = if (unifiedRoute != null) AtomicReference<NativeMailboxEpoch.Lease?>() else null
        val requestChanges = if (routed && changes != null) JSONObject(changes.toString()) else changes
        val request = JSONObject().put("action", action).put("id", id).put("path", path)
            .put("folder", current.opt("folder")).put("changes", requestChanges)
        if (action in listOf("read", "star", "seen")) {
            val row = current.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1)
            if (row == null || row.isNull("key")) return error("Message changed. Refresh the mailbox.")
            request.put("key", row.getString("key"))
            if (action != "read") request.put("enabled", !row.optBoolean(if (action == "star") "star" else "read"))
        }
        if (action in listOf("star", "seen", "batch", "read")) {
            val row = current.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1)
            if (action != "read" || row?.optBoolean("read") == false) {
                val affected = unifiedRoute?.source?.owner ?: owner(current.optJSONObject("draftOwner"))
                // Invalidating on admission also covers partial/uncertain
                // server outcomes. Never estimate flags from visible rows.
                invalidateCounts(affected)
            }
        }
        val admittedRoute = routeEpoch
        val admittedReader = readerEpoch
        val admittedRefreshScope = scope(current)
        val explicitMailboxRefresh = (action == "refresh" || action == "batch" || action == "star" || action == "seen") && !reading && !current.optBoolean("unified")
        val admittedRead = if (action == "read") {
            // Draining the live fallback after a cache miss continues the same gesture.
            pendingRead.value ?: startRead(current.getJSONArray("rows").getJSONObject(id as Int))
        } else null
        beginOperation(when (action) {
            "refresh" -> OperationKind.REFRESH
            "read", "folder", "older", "newer", "cache" -> OperationKind.NAVIGATION
            else -> OperationKind.MUTATION
        })
        viewModelScope.launch {
            val lease = if (action == "oauth") OAuthForeground.leases.admit() else null
            if (action == "oauth" && lease == null) {
                finishOperation()
                error("Previous sign-in is still closing. Try again.")
                return@launch
            }
            if (lease != null) oauthLease = lease
            val priorRecord = if (lease != null) active else null
            val priorIdentity = priorRecord?.let(::identity)
            var terminalOAuth = false
            var batchLiveReply = false
            try {
                // Explicit sign-in can change the native account incarnation
                // even if the subsequent vault write fails. Retire its old MCP
                // resource before authentication, not after updating the UI.
                if (action in listOf("connect", "oauth") && id is JSONObject)
                    withContext(MailEngine.worker) {
                        app.smallthingz.bettermail.mcp.McpAccountDirectory.retire(getApplication<Application>(), id)
                    }
                if (unifiedRoute != null) {
                    var opened = false
                    suspend fun retireUnverifiedRoute() {
                        // The cache open already detached the previous native
                        // reader. A denied/uncertain response may not leave a
                        // stale UI reader targeting the newly opened owner.
                        val response = runCatching {
                            call(JSONObject().put("action","cache").put("path",directory).put("id",false),
                                adopt=false,routeLease=routeLease,requireLease=true)
                        }.getOrNull()
                        // Another ViewModel/worker action may already have
                        // superseded this call. Do not touch that context or
                        // adopt/erase a newer reader.
                        if (response?.optBoolean("routeSuperseded") == true) return
                        val detached = response?.opt("empty") == true
                        active = null
                        if (preview == null) {
                            reading = false
                            fromUnified = false
                            readerOrigin = null
                        }
                        publishPage(if (detached) current else JSONObject())
                    }
                    val admitted = try {
                        UnifiedMailboxRoute.admit(unifiedRoute,{ records }) { source ->
                            opened = true
                            call(JSONObject().put("action", "cache").put("path", directory)
                                .put("id", identity(source)).put("changes", JSONObject().put("folderKey", unifiedRoute.source.folderKey)),
                                adopt = false, routeLease = routeLease)
                        }
                    } catch (cancelled: CancellationException) {
                        if (opened) withContext(NonCancellable) { retireUnverifiedRoute() }
                        throw cancelled
                    } catch (_: Exception) { null }
                    if (admitted == null) {
                        if (opened) withContext(NonCancellable) { retireUnverifiedRoute() }
                        error("Message or account changed. Refresh the mailbox.")
                        return@launch
                    }
                    active = admitted.record
                    request.put("folder",admitted.remapped.folder)
                    if (action == "batch") {
                        requestChanges?.remove("unifiedIds")
                        admitted.remapped.destination?.let { requestChanges?.put("destination",it) }
                    } else request.put("id",admitted.remapped.positions.single())
                }
                val offline = routed || current.optBoolean("cached")
                var reply = when {
                    action == "cache" -> {
                        val record = id as JSONObject
                        val snapshot = cache(record)
                        if (snapshot.has("rows") || snapshot.has("error")) snapshot else {
                            // Opening another account has already detached the previous transport.
                            if (preview == null) reading = false
                            active = if (snapshot.optJSONObject("draftOwner") != null) record else null
                            // This is explicitly an owner-only local state,
                            // not a successful mailbox. Preserve it if IMAP
                            // reconnect fails so durable drafts stay usable.
                            publishPage(snapshot)
                            call(JSONObject().put("action", if (record.has("refresh")) "restore" else "connect")
                                .put("id", record))
                        }
                    }
                    offline && action == "submit" -> {
                        val online = resume(null)
                        if (online.optBoolean("live")) {
                            reading = false
                            publishPage(online)
                            call(request)
                        } else online
                    }
                    offline && action in listOf("refresh", "seen", "star", "batch") -> resume(request,routeLease)
                    offline && action in listOf("read", "folder", "older", "newer") -> {
                        val local = call(request,routeLease=routeLease,requireLease=routeLease!=null)
                        if (local.label("error") == "Not cached. Refresh to reconnect." &&
                            (admittedRead == null || pendingRead.value === admittedRead)) resume(request,routeLease) else local
                    }
                    else -> call(request,routeLease=routeLease,requireLease=routeLease!=null)
                }
                // A serialized worker cannot be interrupted inside JNI. A later
                // A after A → B → A still owns a distinct reader and handles.
                if (admittedRead != null && pendingRead.value !== admittedRead) {
                    if (routed) active = null
                    return@launch
                }
                confirmRemoval(reply)
                if (routed && (action != "read" || !reply.has("rows"))) {
                    active = null
                    if (reply.has("rows")) {
                        publishPage(merged(UnifiedFolders.current(current)))
                        if (reply.optBoolean("stale")) error(reply.label("status"))
                    } else events.send(reply)
                    return@launch
                }
                // A delayed move can finish after another message was opened.
                // Reopen by key so the native attachment handles follow that message.
                if (preview == null && runningTransfer != null && reading && reply.has("rows") &&
                    sameMailReaderEpoch(admittedRoute, routeEpoch, admittedReader, readerEpoch)) {
                    val key = current.optJSONArray("rows")?.optJSONObject(current.optInt("selected", -1))?.optString("key")
                    val index = uniqueIndex(reply.optJSONArray("rows")) { it.optString("key") == key }
                    if (index != null) {
                        val reopened = call(JSONObject().put("action", "read").put("id", index)
                            .put("key", key).put("folder", reply.getInt("folder")))
                        if (reopened.has("rows")) reply = reopened
                    }
                }
                if (action == "batch" && changes?.has("next") == true && reply.has("rows") && reading &&
                    sameMailReaderEpoch(admittedRoute, routeEpoch, admittedReader, readerEpoch)) {
                    publishPage(reply)
                    val next = minOf(changes.getInt("next"), reply.getJSONArray("rows").length() - 1)
                    if (next >= 0) reply = call(JSONObject().put("action", "read").put("id", next)
                        .put("key", reply.getJSONArray("rows").getJSONObject(next).getString("key"))
                        .put("folder", reply.getInt("folder")))
                }
                if (reply.has("authorize")) {
                    val signIn = checkNotNull(lease)
                    polling = true
                    // The visible Activity promotes the same-process short
                    // service before opening the browser. No URL is sent to it.
                    events.send(reply.put("oauthLease", signIn.id))
                    val ready = withTimeoutOrNull(10_000L) { signIn.promoted.await() } == true
                    if (!ready) OAuthForeground.cancel(getApplication<Application>(), signIn)
                    while (ready && polling && OAuthForeground.leases.active(signIn)) {
                        delay(450)
                        if (!polling || !OAuthForeground.leases.active(signIn)) break
                        reply = call(JSONObject().put("action", "oauth-poll"), signIn)
                        if (!reply.optBoolean("waiting")) {
                            terminalOAuth = true
                            break
                        }
                    }
                    if (!terminalOAuth || !polling || !OAuthForeground.leases.active(signIn)) {
                        // Cancellation wins even if the native token exchange
                        // completed during the final in-flight poll. Do not
                        // save that sign-in or leave its account active.
                        // The worker marker, not a returned JSON receipt,
                        // determines whether the native account needs rollback.
                        reply = JSONObject().put("error", if (!ready)
                            "Could not keep sign-in active. Try again."
                            else "Sign-in cancelled or timed out. Try again.")
                    }
                    polling = false
                } else if (lease != null) terminalOAuth = true
                if (reply.has("rows")) {
                    if (preview == null && routed) {
                        fromUnified = true
                        readerOrigin = current
                    }
                    // The core receipt remains authoritative; do not reopen a
                    // reader after the user navigated to settings or closed it.
                    val readerStillOwned = preview == null && sameMailReaderEpoch(admittedRoute, routeEpoch, admittedReader, readerEpoch)
                    fun selectedKey(view:JSONObject):String? = view.optJSONArray("rows")
                        ?.optJSONObject(view.optInt("selected",-1))?.opt("key") as? String
                    fun exactLong(value:Any?):Long?=when(value){
                        is Int->value.toLong()
                        is Long->value
                        else->null
                    }
                    val oldOriginal=current.optJSONObject("original")
                    val nativeOriginal=reply.optJSONObject("retainedOriginal")
                    val requestedKey=request.opt("key") as? String
                    val retainedFlagReader = reading && action=="star" && current.optInt("selected",-1)==id &&
                        retainFlagReader(admittedRefreshScope,scope(reply),page.value,readerStillOwned,
                            selectedKey(current),requestedKey,selectedKey(reply)) &&
                        sameRetainedFlagOriginal(exactLong(oldOriginal?.opt("id")),exactLong(oldOriginal?.opt("size")),
                            exactLong(nativeOriginal?.opt("id")),exactLong(nativeOriginal?.opt("size")),
                            requestedKey,nativeOriginal?.opt("key") as? String)
                    if(retainedFlagReader){
                        for(key in listOf("body","rich","headers","files","original","reply","replyFields","replyAllFields","responsive"))
                            reply.put(key,current.opt(key))
                    }
                    if (readerStillOwned) reading = action == "read" || retainedFlagReader || (action == "batch" && !reply.isNull("selected"))
                    else if (preview == null && action != "star") reading = false
                    if (preview == null && action in listOf("folder", "cache", "connect", "oauth", "maildir")) filter = ""
                    if (action in listOf("cache", "oauth", "connect")) {
                        val record = id as JSONObject
                        if (preview == null) fromUnified = false
                        if (!unifiedCompose) preference.edit().putBoolean("unified", false).apply()
                        val login = when {
                            action == "oauth" -> {
                                val login = credentials()
                                if (lease == null || login == null || !OAuthForeground.leases.commitResult(lease)) {
                                    error("Sign-in cancelled or unavailable. Try again.")
                                    return@launch
                                }
                                login
                            }
                            action == "cache" && record.has("refresh") && reply.optBoolean("live") -> credentials() ?: record
                            else -> record
                        }
                        if (action == "oauth") {
                            val owner = checkNotNull(lease)
                            val admittedLogin = checkNotNull(login)
                            val items = orderedAccounts(records, id, admittedLogin)
                            // Admission is already explicit. Vault persistence
                            // and exact native confirmation are one worker
                            // transaction even if the Activity/model clears.
                            // Failure leaves the marker for prior-owner rollback.
                            withContext(NonCancellable + MailEngine.worker) {
                                check(OAuthForeground.leases.isCommitted(owner))
                                MailEngine.unconfirmedOAuth.persistAndConfirm(owner) {
                                    // The browser may return a different account from the
                                    // originally requested owner. Retire its scope before commit.
                                    app.smallthingz.bettermail.mcp.McpAccountDirectory.retire(getApplication<Application>(), admittedLogin)
                                    commitAccountsOnWorker(items)
                                    app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), items, admittedLogin)
                                }
                            }
                            update(items)
                            active = admittedLogin
                            adoptCounts(reply, freshLive = reply.optBoolean("live"))
                        } else {
                            active = login
                            if (login != null) {
                                val items = orderedAccounts(records, id, login)
                                if (items !== records) save(items, if (action == "connect") login else null)
                            }
                        }
                    } else if (action == "maildir") active = null
                    if (reply.optBoolean("cached") && active?.has("refresh") == true) reply.put("signedIn", activeUser)
                    // Capture before publication. Host selection is not an
                    // action request; only a current successful explicit
                    // refresh may rebind it by exact stable key.
                    refreshSelection.record(explicitMailboxRefresh, reply.optBoolean("live") && !reply.optBoolean("cached"),
                        !reading && sameMailReaderEpoch(admittedRoute, routeEpoch, admittedReader, readerEpoch),
                        current, reply, page.value, admittedRefreshScope, scope(reply))
                    publishPage(reply)
                    batchLiveReply = action == "batch" && liveMailbox(reply)
                    if (reply.optBoolean("previews")) warm(reply)
                    if (preview == null && reading && action != "star") {
                        if (reply.optBoolean("live")) finishRead(routeLease)
                        else if (action == "read" && !reply.getJSONArray("rows").getJSONObject(reply.getInt("selected")).optBoolean("read")) {
                            syncRead(reply, request, unifiedRoute, routeLease)
                        }
                    }
                } else {
                    events.send(reply)
                    if (action == "submit" && page.value.optBoolean("live")) renewCredentials()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (admittedRead == null || pendingRead.value === admittedRead)
                    error(if (action == "submit") "Delivery uncertain. Check Sent before resending." else "Mail operation failed")
            }
            finally {
                var safeToDrain = true
                if (lease != null) {
                    // Even when the ViewModel is cleared, keep the opaque lease
                    // until the same serialized native listener is retired.
                    // Do not let a stale cancel reach a later OAuth attempt.
                    polling = false
                    withContext(NonCancellable) {
                        var restored: JSONObject? = null
                        val cleaned = withContext(MailEngine.worker) {
                            if (!OAuthForeground.leases.owns(lease)) false
                            else {
                                val cancelled = terminalOAuth || runCatching {
                                    call(JSONObject().put("action", "oauth-cancel")).optBoolean("closed")
                                }.getOrDefault(false)
                                if (!MailEngine.unconfirmedOAuth.owns(lease)) cancelled
                                else {
                                    // No newer cache/account operation has
                                    // superseded this native outcome. Restore
                                    // only the exact prior admitted cache owner
                                    // (or explicit no owner) before release.
                                    restored = runCatching {
                                        call(JSONObject().put("action", "cache").put("path", directory)
                                            .put("id", priorIdentity ?: false))
                                    }.getOrNull()
                                    // The cache action closes native online/
                                    // session before reading metadata. If its
                                    // response cannot be read, close explicitly.
                                    val closed = !MailEngine.unconfirmedOAuth.owns(lease) || runCatching {
                                        call(JSONObject().put("action", "logout")).optBoolean("closed")
                                    }.getOrDefault(false)
                                    closed
                                }
                            }
                        }
                        if (cleaned) {
                            OAuthForeground.finish(getApplication<Application>(), lease)
                            if (oauthLease === lease) oauthLease = null
                            if (restored != null && viewModelScope.coroutineContext[Job]?.isActive == true) {
                                active = priorRecord
                                page.value = restored!!.takeIf { it.has("rows") || it.optBoolean("empty") } ?: JSONObject()
                                reading = false
                            }
                        } else {
                            // Fail closed rather than allow a newer OAuth
                            // lease atop an unverified native pending/account.
                            safeToDrain = false
                            OAuthForeground.stopProtection(getApplication<Application>(), lease)
                            if (viewModelScope.coroutineContext[Job]?.isActive == true) {
                                page.value = JSONObject()
                                reading = false
                                error("Sign-in cleanup failed. Reopen MyMail before trying again.")
                            }
                        }
                    }
                }
                if (!safeToDrain) deferredNavigation.take()?.let {
                    error("${it.label} not opened: sign-in cleanup failed. Reopen MyMail.")
                }
                if (action == "batch" && !batchLiveReply && !refreshMutations.isEmpty) {
                    refreshMutations.clear()
                    error("Remaining queued mail actions were not sent after an uncertain operation.")
                }
                finishOperation(drain = safeToDrain && viewModelScope.coroutineContext[Job]?.isActive == true)
            }
        }
    }

    private fun finishRead(routeLease: AtomicReference<NativeMailboxEpoch.Lease?>? = null) = viewModelScope.launch {
        passiveOperation {
            withContext(MailEngine.worker) {
                if (routeLease != null && !MailEngine.mailboxEpoch.owns(routeLease.get())) return@withContext
                if (!MailEngine.finishRead()) error("Could not mark message as read")
            }
        }
    }

    // Paint disk hits first. Revalidate the original key on the server only for unread mail.
    private fun syncRead(snapshot: JSONObject, request: JSONObject, unifiedRoute: UnifiedMailboxRoute.Captured? = null,
                         routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null) = viewModelScope.launch {
        delay(350)
        if (!reading || page.value !== snapshot || mailBusy() || preview != null || loadingPreview != null) return@launch
        val admittedRequest = if (unifiedRoute != null) {
            val remapped = UnifiedMailboxRoute.remap(unifiedRoute,snapshot)
            val selected = snapshot.optJSONArray("rows")?.optJSONObject(snapshot.optInt("selected",-1))
            val current = UnifiedMailboxRoute.currentRecord(records,unifiedRoute.source.owner)
            if (remapped == null || current == null || UnifiedMailboxRoute.owner(active) != unifiedRoute.source.owner ||
                request.opt("key") != unifiedRoute.rows.single().key ||
                selected?.opt("key") != unifiedRoute.rows.single().key) return@launch
            active = current
            JSONObject(request.toString()).put("folder",remapped.folder).put("id",remapped.positions.single())
        } else request
        invalidateCounts(unifiedRoute?.source?.owner ?: owner(snapshot.optJSONObject("draftOwner")))
        beginOperation(OperationKind.MUTATION)
        try {
            val online = resume(admittedRequest,routeLease)
            if (online.optBoolean("live") && (backgroundPage ?: page.value) === snapshot) {
                publishPage(online)
                finishRead(routeLease)
            } else error(online.label("error").ifBlank { "Could not mark message as read" })
        } catch (_: Exception) { error("Could not mark message as read") }
        finally { finishOperation() }
    }

    private suspend fun resume(changes: JSONObject?,routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null): JSONObject {
        val record = checkNotNull(active)
        val reply = call(JSONObject().put("action", "resume").put("id", record).put("changes", changes),
            routeLease=routeLease,requireLease=routeLease!=null)
        if (reply.optBoolean("live")) renewCredentials(routeLease)
        return reply
    }

    private suspend fun credentials(routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null) = withContext(MailEngine.worker) {
        if (routeLease != null && !MailEngine.mailboxEpoch.owns(routeLease.get())) null
        else MailEngine.credentials().takeIf(String::isNotEmpty)?.let(::JSONObject)
    }

    private suspend fun renewCredentials(routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null) {
        val old = active ?: return
        if (!old.has("refresh")) return
        val login = credentials(routeLease) ?: return
        if (routeLease != null && UnifiedMailboxRoute.owner(login) != UnifiedMailboxRoute.owner(old)) return
        if (login.optString("refresh") == old.optString("refresh")) return
        active = login
        save(records.map { if (it === old) login else it })
    }

    private suspend fun save(items: List<JSONObject>, replaceMcpAccount: JSONObject? = null) {
        update(items)
        try { withContext(MailEngine.worker) {
            commitAccountsOnWorker(items)
            app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), items, replaceMcpAccount)
        } }
        catch (_: Exception) { error("Could not save sign-in") }
    }

    private suspend fun passiveCall(request: JSONObject) = passiveOperation { call(request, adopt = false) }

    // Register before dispatch so a tap can use the cache while the server
    // acknowledges a read, even when the foreground progress bar is idle.
    private suspend fun <T> passiveOperation(work: suspend () -> T): T {
        ++passiveOperations
        try { return work() }
        finally {
            --passiveOperations
            drainNavigation()
        }
    }

    private val downloadsByOwner = mutableMapOf<Pair<String, String>, Job>()

    private fun downloadHistory(id: JSONObject, first: Int, visible: JSONObject? = null) {
        val key = owner(id) ?: return
        downloadsByOwner.remove(key)?.cancel()
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                var next = first
                var bound = visible
                while (next > 0) {
                    delay(40)
                    if (bound != null && page.value !== bound) break
                    if (navigationPending) { delay(250); continue }
                    val current = page.value
                    val request = JSONObject().put("action", "backfill").put("page", next).put("id", id)
                    val reply = passiveCall(request)
                    if (reply.has("previewRows") && !reading && !navigationPending && page.value === current &&
                        UnifiedMailboxRoute.currentRecord(records, key) != null) {
                        val updated = fillMailPreviews(current, key, reply)
                        if (bound != null) bound = updated
                        publishPage(updated)
                    }
                    next = reply.optInt("next", 0)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Retry missing pages on the next refresh. */ }
            finally { if (downloadsByOwner[key] === coroutineContext[Job]) downloadsByOwner.remove(key) }
        }
        downloadsByOwner[key] = job
        job.start()
    }

    private fun warm(current: JSONObject) {
        val routeAtRequest = routeEpoch
        viewModelScope.launch {
            kotlinx.coroutines.yield()
            if (navigationPending || page.value !== current || routeEpoch != routeAtRequest) return@launch
            // One passive worker call only, admitted before any later busy
            // foreground sequence. The main-thread busy gate prevents a new
            // warm from being queued between the latter's awaited core calls.
            val warmed = try { passiveCall(JSONObject().put("action", "warm")) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return@launch }
            if (!navigationPending && page.value === current && routeEpoch == routeAtRequest && warmed.optBoolean("warmed")) {
                publishPage(warmed)
                val fromStart = warmed.optBoolean("newer") || warmed.optBoolean("largePending")
                if (warmed.optBoolean("older") || fromStart)
                    active?.let { downloadHistory(identity(it), if (fromStart) 1 else 2, warmed) }
            }
        }
    }

    private suspend fun call(input: JSONObject, pollLease: OAuthLeaseRegistry.Lease? = null, adopt: Boolean = true,
                             routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null, requireLease:Boolean = false): JSONObject {
        val action = input.optString("action")
        if (action in listOf("connect", "restore", "oauth-poll", "refresh") ||
            action == "resume" && (input.isNull("changes") || input.optJSONObject("changes")?.optString("action") == "refresh"))
            input.put("accountCounts", true)
        val result = withContext(MailEngine.worker) {
            // Advance/check on the SAME worker immediately before page().
            val token=MailEngine.mailboxEpoch.enter(routeLease?.get(),requireLease,changesContext=action !in setOf("unified","warm","images","backfill","draft-sync"))
                ?: return@withContext JSONObject().put("routeSuperseded",true)
                    .put("error","Message or account changed. Refresh the mailbox.")
            routeLease?.set(token)
            if (action == "cache") input.put("dataAnchor", directory).put("dataPath", directory)
            if (pollLease != null) {
                check(action == "oauth-poll" && OAuthForeground.leases.owns(pollLease))
                MailEngine.unconfirmedOAuth.begin(pollLease)
            }
            val payloads = arrayOfNulls<ByteArray>(3)
            JSONObject(MailEngine.page(input.toString(), payloads)).apply {
                // Exact worker-owned native OAuth receipt; keep uncertain
                // installation until persisted or superseded by native close.
                if (action == "cache" || action == "logout" && optBoolean("closed") ||
                    action in listOf("connect", "maildir", "resume", "restore") && has("rows"))
                    MailEngine.unconfirmedOAuth.superseded()
                if (pollLease != null) MailEngine.unconfirmedOAuth.completed(pollLease, has("rows"))
                payloads[0]?.let { put("body", it.decodeToString()) }
                payloads[1]?.let { put("rich", it.decodeToString()) }
                payloads[2]?.let { put("data", it.decodeToString()) }
            }
        }
        if (pollLease == null && adopt) adoptCounts(result, freshLive = input.optBoolean("accountCounts") && result.optBoolean("live"))
        return result
    }
}
