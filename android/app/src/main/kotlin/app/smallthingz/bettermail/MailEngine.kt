package app.smallthingz.bettermail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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

internal class MailModel(app: Application) : AndroidViewModel(app) {
    private class CredentialSyncStepFailure(val step: String, val failure: Throwable) : RuntimeException(failure)
    private inline fun <T> credentialSyncStep(step: String, work: () -> T): T = try { work() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Throwable) { throw CredentialSyncStepFailure(step, failure) }

    private fun recordCredentialSyncFailure(failure: Throwable?) {
        val status = getApplication<Application>().getSharedPreferences("centeral-sync-status", 0).edit()
        if (failure == null) status.clear()
        else {
            val source = (failure as? CredentialSyncStepFailure)?.failure ?: failure
            status.putString("failure", (source as? CenteralFailure)?.kind?.name ?: "Unknown")
            status.putString("step", (failure as? CredentialSyncStepFailure)?.step ?: "setup")
        }
        check(status.commit())
    }

    private suspend fun credentialOperation(work: () -> List<JSONObject>) {
        check(!mailBusy())
        beginOperation(OperationKind.MUTATION)
        try {
            withContext(NonCancellable) {
                val next = withContext(MailEngine.worker) { work() }
                active = active?.let { old -> next.firstOrNull { owner(it) == owner(old) } }
                update(next)
            }
        } finally { finishOperation() }
    }

    suspend fun publishCredentialsToCenteral(approvedSigner: String) = credentialOperation {
        val local = vault.accounts()
        val prior = vault.syncSettings()
        val settings = Credentials.SyncSettings(approvedSigner)
        if (prior != null && prior.signer == approvedSigner && prior.pending.isNotEmpty()) {
            settings.account = prior.account
            settings.pending.addAll(prior.pending)
        } else {
            settings.pending.addAll(CredentialSnapshot.saved(local).keys)
        }
        syncOnWorker(settings, local, publish = true, register = true)
    }

    private fun syncOnWorker(settings: Credentials.SyncSettings, local: List<JSONObject>,
                             publish: Boolean, register: Boolean = false, includeLocal: Boolean = false): List<JSONObject> {
        val context = getApplication<Application>()
        val provider = credentialSyncStep("provider") { AndroidCenteralProvider(context, settings.signer) }
        val client = CenteralReadClient(provider)
        val owner = credentialSyncStep("identity") { client.discover() }
        centeralRequire(settings.account.isEmpty() || settings.account == owner.account, CenteralFailureKind.OwnerChanged)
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
        // An empty response after an owner change or replication delay is not permission to initialize.
        centeralRequire(register || snapshots.isNotEmpty(), CenteralFailureKind.Unavailable)
        val snapshot = CredentialSnapshot(snapshots)
        if (includeLocal) settings.pending.addAll(snapshot.missing(local))
        if (publish || settings.pending.isNotEmpty()) {
            val bytes = snapshot.publish(local, settings.pending)
            val ownKey = AndroidCenteralProvider.deviceKey(current.id)
            val own = credentialSyncStep("read-own") { provider.readCredentials(owner, ownKey) }
            if (own == null || !own.contentEquals(bytes))
                credentialSyncStep("publish") { provider.publishCredentials(owner, ownKey, bytes) }
            settings.pending.clear()
        }
        settings.account = owner.account
        val next = if (publish && !register) local else snapshot.merge(local)
        vault.save(next, settings)
        app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(context, next)
        recordCredentialSyncFailure(null)
        return next
    }

    private fun commitAccountsOnWorker(items: List<JSONObject>) {
        val prior = runCatching { vault.syncSettings() }.getOrNull()
        val settings = prior ?: automaticSyncSettings(items)
        if (settings != null) settings.pending.addAll(CredentialSnapshot.changed(vault.accounts(), items))
        // Persist the dirty owners in the same encrypted preferences transaction as the accounts.
        vault.save(items, settings)
        if (settings != null && settings.pending.isNotEmpty()) {
            runCatching { syncOnWorker(settings, items, publish = true, register = prior == null) }
                .onFailure { android.util.Log.w("BetterMail", "Centeral credential sync pending") }
        }
    }

    private fun automaticSyncSettings(local: List<JSONObject>): Credentials.SyncSettings? {
        val context = getApplication<Application>()
        if (context.checkSelfPermission(AndroidCenteralProvider.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return null
        val signer = AndroidCenteralProvider.currentSigner(context)
        val prior = runCatching { vault.syncSettings() }.getOrNull()
        if (prior != null && prior.signer == signer) return prior
        return Credentials.SyncSettings(signer).also { it.pending.addAll(CredentialSnapshot.saved(local).keys) }
    }

    suspend fun exportCredentials(uri: android.net.Uri, passphrase: String? = null) = withContext(MailEngine.worker) {
        val entries = vault.accounts().filter { it.has("password") || it.has("refresh") }
        val document = JSONObject().put("format", "bettermail-credentials").put("version", 1)
            .put("accounts", JSONArray(entries)).toString().toByteArray(Charsets.UTF_8)
        require(document.size <= 256 * 1024) { "Credential file too large" }
        val output = if (passphrase == null) document else CredentialFileCrypto.encrypt(document, passphrase)
        getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(output) }
    }

    suspend fun importCredentials(uri: android.net.Uri, passphrase: String? = null) = credentialOperation {
        val input = getApplication<Application>().contentResolver.openInputStream(uri)!!.use {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() <= 256 * 1024 + 49) {
                val n = it.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val bytes = if (passphrase == null) input else CredentialFileCrypto.decrypt(input, passphrase)
        val next = CredentialSnapshot.importFile(bytes, vault.accounts())
        commitAccountsOnWorker(next)
        app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), next)
        next
    }

    suspend fun importCredentialsFromCenteral(approvedSigner: String) = credentialOperation {
        val local = vault.accounts()
        val prior = vault.syncSettings()
        val settings = Credentials.SyncSettings(approvedSigner)
        if (prior != null && prior.pending.isNotEmpty()) {
            centeralRequire(prior.signer == approvedSigner, CenteralFailureKind.OwnerChanged)
            settings.account = prior.account
            settings.pending.addAll(prior.pending)
        }
        syncOnWorker(settings, local, publish = false, includeLocal = true)
    }

    suspend fun synchronizeCredentials() = credentialOperation {
        val local = vault.accounts()
        val settings = automaticSyncSettings(local) ?: return@credentialOperation local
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
                val failure = runCatching { synchronizeCredentials() }.exceptionOrNull()
                if (failure == null) return@launch
                recordCredentialSyncFailure(failure)
                val kind = (failure as? CenteralFailure)?.kind?.name ?: "Unknown"
                android.util.Log.w("BetterMail", "Centeral credential sync pending: $kind")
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
    private data class Transfer(val account: Pair<String,String>, val unified: Boolean,
        val folder: String, val keys: Set<String>, val action: String, val destination: String?,
        var ready: Boolean = false) {
        val removes get() = action == "move" || action == "trash"
    }
    private val transfers = ArrayDeque<Transfer>()
    private var runningTransfer: Transfer? = null
    val hidden = MutableStateFlow(emptySet<Pair<Int,String>>())

    fun source(view: JSONObject, index: Int): JSONObject? {
        if (!view.optBoolean("unified")) return view
        return UnifiedMailboxRoute.sourceMetadata(view,index)
    }

    private fun folderKey(view: JSONObject) = view.optJSONArray("folders")
        ?.optJSONObject(view.optInt("folder",-1))?.optString("key")

    private fun refreshHidden() {
        val view = page.value
        hidden.value = transfers.filter { it.removes }.flatMap { t ->
            if (t.unified != view.optBoolean("unified")) emptyList()
            else if (t.unified) {
                val source = UnifiedMailboxRoute.source(view,t.account)
                if (source == null || source.folderKey != t.folder ||
                    UnifiedMailboxRoute.currentRecord(records,t.account) == null) emptyList()
                else t.keys.map { source.index to it }
            } else if (folderKey(view) != t.folder || owner(view.optJSONObject("draftOwner")) != t.account) emptyList()
            else t.keys.map { -1 to it }
        }.toSet()
    }

    fun transfer(view: JSONObject, rows: List<JSONObject>, action: String, destination: String?): (() -> Unit)? {
        if (rows.isEmpty()) return null
        val index = rows.first().optInt("accountIndex",-1)
        val unified = view.optBoolean("unified")
        val captured = if (unified) UnifiedMailboxRoute.capture(view,rows) ?: return null else null
        val source = captured?.source?.value ?: source(view,index) ?: return null
        val account = captured?.source?.owner ?: owner(source.optJSONObject("draftOwner")) ?: return null
        val folder = captured?.source?.folderKey ?: folderKey(source) ?: return null
        val keys = captured?.rows?.map { it.key }?.toSet() ?: rows.map { it.getString("key") }.toSet()
        if (unified && UnifiedMailboxRoute.currentRecord(records,account) == null ||
            keys.size != rows.size || rows.any { it.optInt("accountIndex",-1) != index } ||
            transfers.any { it.removes && it.account == account && it.folder == folder && it.keys.any(keys::contains) }) return null
        if (unified && destination != null &&
            (destination == folder || uniqueIndex(source.optJSONArray("folders")) { it.opt("key") == destination } == null)) return null
        val item = Transfer(account, unified, folder, keys, action, destination)
        transfers.addLast(item)
        if (!item.removes) {
            item.ready = true
            drainNavigation()
            return {}
        }
        if (reading) reading = false
        refreshHidden()
        viewModelScope.launch {
            delay(4500)
            item.ready = true
            drainNavigation()
        }
        return {
            if (item !== runningTransfer && transfers.remove(item)) {
                refreshHidden()
                drainNavigation()
            }
        }
    }

    private fun startTransfer(t: Transfer): Boolean {
        val view = page.value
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
        if (rows.size != t.keys.size || rows.map { it.optString("key") }.toSet() != t.keys ||
            t.unified && UnifiedMailboxRoute.capture(view,rows) == null) return false
        val changes = JSONObject()
        if (t.unified) changes.put("unifiedIds", org.json.JSONArray(rows.map { it.getInt("id") }))
        if (t.destination != null) {
            val dest = uniqueIndex(source.optJSONArray("folders")) { it.opt("key") == t.destination } ?: return false
            changes.put("destination", dest)
        }
        if (t.unified && (UnifiedMailboxRoute.capture(view,rows,changes.opt("destination")) == null ||
                t.action in listOf("move","copy") && !changes.has("destination"))) return false
        runningTransfer = t
        send("batch", org.json.JSONArray(rows.map { it.getString("key") }), t.action, changes)
        return true
    }

    private fun drainNavigation() {
        if (mailBusy()) return
        if (!refreshMutations.isEmpty) {
            val current = page.value
            if (!refreshMutations.mayDrain(scope(current), readerEpoch, liveMailbox(current))) {
                refreshMutations.clear()
                error("Queued mail actions not sent: mailbox changed. Try again.")
            } else {
                val mutation = refreshMutations.take()
                if (mutation != null) {
                    val target = mutation.resolve(messageKeys(current), folderKeys(current), current.optBoolean("trash"))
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
            if (startTransfer(first)) return
            transfers.removeFirst()
            refreshHidden()
            error("Message no longer in this folder.")
        }
        val next = deferredNavigation.take() ?: return
        if (!next.execute()) error("${next.label} not opened: mailbox or settings changed. Try again.")
    }
    private var nextRefresh = android.os.SystemClock.elapsedRealtime() + 60_000
    fun refreshDue() = android.os.SystemClock.elapsedRealtime() >= nextRefresh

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
            nextRefresh = android.os.SystemClock.elapsedRealtime() + 60_000
        runningTransfer?.let { transfers.remove(it); runningTransfer = null }
        refreshHidden()
        mutationBusy.value = false
        operationKind.value = OperationKind.IDLE
        busy.value = false
        if (drain) drainNavigation()
    }
    private fun deferNavigation(label: String, execute: () -> Boolean) {
        // A new explicit navigation makes any not-yet-dispatched mailbox
        // mutation stale. Never perform a hidden action later just because
        // the old page remains visible while its network call drains.
        val cancelledMutations = !refreshMutations.isEmpty
        if (cancelledMutations) refreshMutations.clear()
        val replaced = deferredNavigation.offer(DeferredNavigation(label, execute))
        error(if (cancelledMutations) "$label queued; earlier mail actions cancelled"
            else if (replaced) "$label will replace the earlier queued navigation"
            else "$label queued until the current mail operation finishes")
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
    val activeHost get() = active?.label("host").orEmpty()
    val activeOAuth get() = active?.has("refresh") == true
    val activeUser get() = active?.label("user").orEmpty()
    var draft: JSONObject? = null

    val localDraftBusy = MutableStateFlow(false)

    fun ownsLocalDraft(owner: JSONObject): Boolean {
        val active = page.value.optJSONObject("draftOwner") ?: return false
        return !page.value.optBoolean("unified") && active.optString("host") == owner.optString("host") &&
            active.optString("user") == owner.optString("user") && owner.optString("host").isNotEmpty()
    }

    suspend fun localDraftRequest(action: String, owner: JSONObject, receipt: JSONObject? = null,
                                  fields: JSONObject? = null): JSONObject {
        check(ownsLocalDraft(owner)) { "Draft account changed" }
        val request = JSONObject().put("action", action).put("owner", owner)
        receipt?.let { request.put("id", it.getString("id")).put("revision", it.getLong("revision")) }
        fields?.let {
            request.put("changes", it)
            if (action == "draft-save" && receipt == null)
                request.put("createToken", it.getString("localCreateToken"))
        }
        val result = call(request)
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
        return result
    }

    fun runLocalDraft(action: String, owner: JSONObject, receipt: JSONObject? = null,
                      fields: JSONObject? = null, done: (Result<JSONObject>) -> Unit): Boolean {
        if (mailBusy() || !ownsLocalDraft(owner)) return false
        localDraftBusy.value = true
        viewModelScope.launch {
            val result = try {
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

    // Survives activity recreation. Only the exact retained composer snapshot
    // receives the revision; no new editor or account can adopt a late result.
    fun persistLocalDraftOnStop(owner: JSONObject, snapshot: JSONObject) {
        if (busy.value || localDraftBusy.value || !ownsLocalDraft(owner)) return
        val old = snapshot.optJSONObject("localDraft")
        draft = snapshot
        runLocalDraft("draft-save", owner, old, snapshot) { result ->
            if (draft === snapshot) {
                result.onSuccess { snapshot.put("localDraft", it.getJSONObject("draft")).put("localSaveUncertain", false) }
                    .onFailure {
                        if (old == null) snapshot.put("localSaveUncertain", true)
                        events.trySend(JSONObject().put("error", if (old == null)
                            "Local draft save unconfirmed. Reopen Local drafts before discarding." else "Local draft could not be saved"))
                    }
            }
        }
    }
    var downloads = emptyList<JSONObject>()

    suspend fun attachment(part: JSONObject): ByteArray = withContext(MailEngine.worker) {
        val id = part.getLong("id")
        val expected = part.getLong("size")
        require(expected in 0..Int.MAX_VALUE.toLong())
        checkNotNull(MailEngine.attachmentBytes(id, expected)) {
            "Attachment unavailable. Reopen the message."
        }.also { check(it.size.toLong() == expected) }
    }
    var route = ""
        set(value) { if (field != value) { field = value; ++routeEpoch } }
    var started = false

    private val preference = app.getSharedPreferences("navigation", 0)
    private var fromUnified = false
    private var readerOrigin: JSONObject? = null

    fun stepUnified(key: String, visible: List<JSONObject>, delta: Int): Boolean {
        if (!fromUnified) return false
        val origin = readerOrigin ?: return true
        val currentOwner = UnifiedMailboxRoute.owner(page.value.optJSONObject("draftOwner"),canonical=true)
        val currentFolder = UnifiedMailboxRoute.folderKey(page.value)
        if (currentOwner == null || currentFolder == null ||
            UnifiedMailboxRoute.owner(active) != currentOwner ||
            UnifiedMailboxRoute.currentRecord(records,currentOwner) == null) return true
        val index = visible.indices.singleOrNull { i ->
            val ref = UnifiedMailboxRoute.row(origin,visible[i])
            ref != null && ref.key == key && ref.owner == currentOwner && ref.folderKey == currentFolder
        }
        if (index != null && !mailBusy()) visible.getOrNull(index + delta)?.let {
            val ref = UnifiedMailboxRoute.row(origin,it)
            if (ref != null && UnifiedMailboxRoute.currentRecord(records,ref.owner) != null)
                send("read",ref.rowId,origin=origin)
        }
        return true
    }

    private suspend fun merged(): JSONObject {
        val ids = org.json.JSONArray(records.map { if (it.has("pending")) JSONObject.NULL else identity(it) })
        return call(JSONObject().put("action", "unified").put("id", ids).put("path", directory))
            .also { check(it.optBoolean("unified")) }
    }

    fun unified() = showUnified(false)
    fun syncUnified() = showUnified(true)
    fun returnToUnified(): Boolean {
        if (!fromUnified) return false
        unified()
        return true
    }

    private fun showUnified(sync: Boolean) {
        if (sync && (mailBusy() || transfers.isNotEmpty())) return
        if (mailBusy() || transfers.isNotEmpty()) {
            val routeAtRequest = routeEpoch
            deferNavigation(if (sync) "Unified refresh" else "Unified inbox") {
                if (routeEpoch != routeAtRequest || sync && !page.value.optBoolean("unified")) false
                else { showUnified(sync); true }
            }
            return
        }
        beginOperation(if (sync) OperationKind.REFRESH else OperationKind.NAVIGATION)
        viewModelScope.launch {
            try {
                reading = false
                fromUnified = false
                active = null
                if (!sync) page.value = merged()
                preference.edit().putBoolean("unified", true).apply()
                if (sync) for (record in records) {
                    if (record.has("pending")) continue
                    cache(record)
                    val result = call(JSONObject().put("action", if (record.has("refresh")) "restore" else "connect")
                        .put("id", record))
                    if (result.optBoolean("live")) {
                        active = record
                        renewCredentials()
                        active = null
                        call(JSONObject().put("action", "warm"))
                    } else error(result.label("error").ifEmpty { "Could not sync account" })
                }
                if (sync) page.value = merged()
            } catch (_: Exception) { error("Could not load unified inbox") }
            finally { finishOperation() }
        }
    }

    fun finishUnifiedCompose() {
        viewModelScope.launch {
            busy.first { !it }
            if (draft == null && preference.getBoolean("unified", false)) unified()
        }
    }

    fun composeFrom(index: Int?, open: (JSONObject) -> Unit) {
        if (draft != null || localDraftBusy.value || busy.value && operationKind.value != OperationKind.REFRESH && runningTransfer == null)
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

    fun start(link: String?) {
        if (started) return
        started = true
        if (!MailEngine.available) return error("Mail engine unavailable. Install the build for this device.")
        viewModelScope.launch {
            beginOperation(OperationKind.NAVIGATION)
            var ready = -1
            var prepared = false
            var retryCredentialSync = false
            try {
                runCatching { withContext(MailEngine.worker) { vault.accounts().let { local ->
                val current = try {
                    automaticSyncSettings(local)?.let { settings ->
                        syncOnWorker(settings, local, publish = true, register = true, includeLocal = true)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    retryCredentialSync = true
                    recordCredentialSyncFailure(failure)
                    val kind = (failure as? CenteralFailure)?.kind?.name ?: "Unknown"
                    android.util.Log.w("BetterMail", "Centeral credential sync pending: $kind")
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
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error("Could not unlock saved accounts") }
                ready = records.indexOfFirst { !it.has("pending") }
                if (ready < 0 || link != null) cache()
                prepared = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error("Could not initialize mail storage") }
            finally { finishOperation(drain = false) }
            if (prepared) when {
                link != null -> send("mailto", path = link)
                ready >= 0 -> unified()
            }
            drainNavigation()
            if (retryCredentialSync) scheduleCredentialSyncRetry()
        }
    }

    private fun update(items: List<JSONObject>) {
        records = items
        val owners = items.mapNotNull { owner(it) }.toSet()
        countFreshness.retainOwners(owners)
        accountCounts.value = accountCounts.value.filterKeys { it in owners }
        accounts.value = items.map { it.getString("user") + " · " + if (it.has("pending")) "Sign in" else it.getString("host") }
    }

    fun signIn(index: Int) {
        val item = records.getOrNull(index) ?: return
        if (item.has("pending")) send("oauth", identity(item).put("provider", item.getString("pending")))
        else send("cache", item)
    }

    fun forget(index: Int) {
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
                    page.value = JSONObject()
                }
                withContext(MailEngine.worker) {
                    commitAccountsOnWorker(remaining)
                    app.smallthingz.bettermail.mcp.McpAccountDirectory.committed(getApplication<Application>(), remaining)
                }
                update(remaining)
                if (page.value.optBoolean("unified")) page.value = merged()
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
    class AccountSettings(val user: String, val host: String, val automatic: Boolean, val pending: Boolean, val outgoing: JSONObject?)
    fun settingsAccount() = records.getOrNull(settingsIndex)?.let {
        AccountSettings(it.getString("user"), it.getString("host"), it.has("refresh"), it.has("pending"), it.optJSONObject("smtp"))
    }
    fun saveOutgoing(settings: JSONObject) {
        val current = records.getOrNull(settingsIndex) ?: return
        if (mailBusy()) { conflict(); return }
        if (current.has("refresh") || current.has("pending")) return
        val updated = JSONObject(current.toString()).put("smtp", settings)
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
                    if (!expected.sameFolder(scope(next)) || index == null) false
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
        if (operationKind.value != OperationKind.REFRESH || localDraftBusy.value || deferredNavigation.hasPending) return false
        val current = page.value
        if (!liveMailbox(current)) return false
        val rows = messageKeys(current)
        val folders = folderKeys(current)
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
                    folders.getOrNull(index) ?: return false
                } else {
                    if (changes != null && changes.has("destination") && !changes.isNull("destination")) return false
                    null
                }
                QueuedMailboxMutation(operation, selected, target)
            }
            else -> return false
        }
        if (mutation.resolve(rows, folders, current.optBoolean("trash")) == null ||
            !refreshMutations.offer(scope(current), readerEpoch, mutation)) return false
        error("Mail action queued until refresh finishes")
        return true
    }

    fun send(action: String, id: Any? = null, path: String? = null, changes: JSONObject? = null, origin: JSONObject? = null) {
        if (!MailEngine.available) return error("Mail engine unavailable")
        if (action == "refresh" && (mailBusy() || transfers.isNotEmpty())) return
        if (transfers.isNotEmpty() && (action in listOf("folder", "older", "newer", "cache") ||
                action == "read" && page.value.optBoolean("unified"))) {
            queueNavigation(action, id, path, changes)
            drainNavigation()
            return
        }
        if (mailBusy()) {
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
                        reading = false
                        fromUnified = false
                        readerOrigin = null
                        page.value = if (detached) current else JSONObject()
                    }
                    val admitted = try {
                        UnifiedMailboxRoute.admit(unifiedRoute,{ records }) { source ->
                            opened = true
                            call(JSONObject().put("action", "cache").put("path", directory)
                                .put("id", identity(source)).put("changes", JSONObject().put("inbox", true)),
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
                            reading = false
                            active = if (snapshot.optJSONObject("draftOwner") != null) record else null
                            // This is explicitly an owner-only local state,
                            // not a successful mailbox. Preserve it if IMAP
                            // reconnect fails so durable drafts stay usable.
                            page.value = snapshot
                            call(JSONObject().put("action", if (record.has("refresh")) "restore" else "connect")
                                .put("id", record))
                        }
                    }
                    offline && action == "submit" -> {
                        val online = resume(null)
                        if (online.optBoolean("live")) {
                            reading = false
                            page.value = online
                            call(request)
                        } else online
                    }
                    offline && action in listOf("refresh", "seen", "star", "batch") -> resume(request,routeLease)
                    offline && action in listOf("read", "folder", "older", "newer") -> {
                        val local = call(request,routeLease=routeLease,requireLease=routeLease!=null)
                        if (local.label("error") == "Not cached. Refresh to reconnect.") resume(request,routeLease) else local
                    }
                    else -> call(request,routeLease=routeLease,requireLease=routeLease!=null)
                }
                if (routed && (action != "read" || !reply.has("rows"))) {
                    active = null
                    if (reply.has("rows")) {
                        page.value = merged()
                        if (reply.optBoolean("stale")) error(reply.label("status"))
                    } else events.send(reply)
                    return@launch
                }
                // A delayed move can finish after another message was opened.
                // Reopen by key so the native attachment handles follow that message.
                if (runningTransfer != null && reading && reply.has("rows") &&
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
                    page.value = reply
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
                    if (routed) {
                        fromUnified = true
                        readerOrigin = current
                    }
                    // The core receipt remains authoritative; do not reopen a
                    // reader after the user navigated to settings or closed it.
                    val readerStillOwned = sameMailReaderEpoch(admittedRoute, routeEpoch, admittedReader, readerEpoch)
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
                    else if (action != "star") reading = false
                    if (action in listOf("folder", "cache", "connect", "oauth", "maildir")) filter = ""
                    if (action in listOf("cache", "oauth", "connect")) {
                        val record = id as JSONObject
                        fromUnified = false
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
                            val items = listOf(admittedLogin) + records.filterNot {
                                it === id || (it.optString("user") == admittedLogin.optString("user") &&
                                    it.optString("host") == admittedLogin.optString("host"))
                            }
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
                            if (login != null && (action == "connect" ||
                                records.firstOrNull() !== login && (!unifiedCompose || login !== record))) {
                                save(listOf(login) + records.filterNot {
                                    it === id || (it.optString("user") == login.optString("user") && it.optString("host") == login.optString("host"))
                                }, if (action == "connect") login else null)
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
                    page.value = reply
                    batchLiveReply = action == "batch" && liveMailbox(reply)
                    if (action == "cache" && changes?.optBoolean("compose") == true)
                        events.send(JSONObject().put("editor", JSONObject().put("returnUnified", unifiedCompose)))
                    if (reply.optBoolean("previews")) warm(reply)
                    if (reading && action != "star") {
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
                                error("Sign-in cleanup failed. Reopen BetterMail before trying again.")
                            }
                        }
                    }
                }
                if (!safeToDrain) deferredNavigation.take()?.let {
                    error("${it.label} not opened: sign-in cleanup failed. Reopen BetterMail.")
                }
                if (action == "batch" && !batchLiveReply && !refreshMutations.isEmpty) {
                    refreshMutations.clear()
                    error("Remaining queued mail actions were not sent after an uncertain operation.")
                }
                finishOperation(drain = safeToDrain && viewModelScope.coroutineContext[Job]?.isActive == true)
            }
        }
    }

    private fun finishRead(routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null) = viewModelScope.launch(MailEngine.worker) {
        if (routeLease != null && !MailEngine.mailboxEpoch.owns(routeLease.get())) return@launch
        if (!MailEngine.finishRead()) error("Could not mark message as read")
    }

    // Paint disk hits first. Revalidate the original key on the server only for unread mail.
    private fun syncRead(snapshot: JSONObject, request: JSONObject, unifiedRoute: UnifiedMailboxRoute.Captured? = null,
                         routeLease:AtomicReference<NativeMailboxEpoch.Lease?>? = null) = viewModelScope.launch {
        delay(350)
        if (page.value !== snapshot || mailBusy()) return@launch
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
            if (online.optBoolean("live") && page.value === snapshot) {
                page.value = online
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

    private fun warm(current: JSONObject) {
        val routeAtRequest = routeEpoch
        viewModelScope.launch {
            delay(220)
            if (mailBusy() || page.value !== current || routeEpoch != routeAtRequest) return@launch
            // One passive worker call only, admitted before any later busy
            // foreground sequence. The main-thread busy gate prevents a new
            // warm from being queued between the latter's awaited core calls.
            val warmed = try { call(JSONObject().put("action", "warm")) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return@launch }
            if (!mailBusy() && page.value === current && routeEpoch == routeAtRequest && warmed.optBoolean("warmed")) page.value = warmed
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
            // Warm only fills previews in the already admitted mailbox.
            val token=MailEngine.mailboxEpoch.enter(routeLease?.get(),requireLease,changesContext=action !in setOf("warm","images"))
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
