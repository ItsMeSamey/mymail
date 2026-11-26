package app.smallthings.email.feature.mcp.ui

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import app.smallthings.email.feature.mcp.fixture.McpFixtureApplication
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow

/** Only the existing isolated test Application is accepted; no personal account directory is queried. */
internal class McpVisualPrivacy(private val app: McpFixtureApplication) {
    init { assertApplication(); assertBackendUnused() }
    private val policyBefore = policyDigests()

    fun assertUnchanged() {
        assertApplication()
        assertBackendUnused()
        check(policyDigests() == policyBefore) { "Fixture policy state changed during capture." }
    }

    private fun assertApplication() {
        check(app.packageName == McpFixtureApplication.PACKAGE)
        check(app.applicationInfo.uid == Process.myUid())
        check(app.packageManager.getApplicationInfo(app.packageName, 0).uid == Process.myUid())
        check(app.applicationInfo.flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        check(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(app.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        check(app.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) == PackageManager.PERMISSION_DENIED)
    }

    private fun assertBackendUnused() {
        check(app.backend.reads.get() == 0 && app.backend.writes.get() == 0) {
            "Visual fixtures must not invoke a mail backend."
        }
    }

    private fun policyDigests(): Map<String, String> {
        val root = File(app.noBackupFilesDir, "email-mcp").canonicalFile
        val files = root.walkTopDown().filter { it.isFile }.take(65).toList()
        check(files.size <= 64)
        check(files.sumOf { it.length() } <= 16L * 1024 * 1024)
        return files.sortedBy { it.path }.associate { file ->
            check(file.canonicalPath.startsWith(root.path + File.separator))
            check(file.length() <= 8L * 1024 * 1024)
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= 8L * 1024 * 1024)
                    digest.update(buffer, 0, count)
                }
            }
            file.relativeTo(root).path to digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** Display data only. Every action path fails; neither provider runtime nor mail backend is reachable. */
internal class McpVisualController(withPreview: Boolean) : McpUiController {
    val mutations = AtomicInteger()
    val previewReads = AtomicInteger()
    val unexpectedReads = AtomicInteger()
    val connection = McpUiConnection(
        id = "visual-connection", revision = 7, name = "Assistant",
        broker = McpUiBroker("Control", "example.test.control"),
        policy = McpUiPolicy(setOf("visual-personal"), McpUiCapability.entries.associateWith {
            when (it) {
                McpUiCapability.APPLICATION, McpUiCapability.READ, McpUiCapability.DRAFT_WRITE, McpUiCapability.MESSAGE_MODIFY -> McpUiDecision.ALLOW
                McpUiCapability.TRASH, McpUiCapability.SEND -> McpUiDecision.ASK
                McpUiCapability.PERMANENT_DELETE -> McpUiDecision.DENY
            }
        }),
        enabled = true,
    )
    val review = McpUiOperationReview(
        request = McpUiOperationRequest("visual-send", 1, "Assistant", "Personal",
            McpUiOperationKind.SEND, "Friday check-in", System.currentTimeMillis() + 120_000),
        fingerprint = "synthetic-immutable-preview-v1",
        from = listOf("Pat <pat@example.test>"),
        to = listOf("Lee <lee@example.test>"),
        cc = listOf("Morgan <morgan@example.test>"),
        bcc = listOf("Dana <dana@example.test>"),
        subject = "Friday check-in",
        body = McpUiBodyPage("Hi Lee,\nThe agenda is attached.\nThanks,\nPat", null, null),
        attachments = listOf(McpUiAttachment("agenda.pdf", 24_576, "a".repeat(64))),
    )
    val expected = McpUiSnapshot(
        accounts = listOf(
            McpUiAccount("visual-personal", "Personal", "pat@example.test"),
            McpUiAccount("visual-work", "Work", "pat@work.example.test"),
        ),
        connections = listOf(connection),
        operationRequests = if (withPreview) listOf(review.request) else emptyList(),
        available = true, enabled = true, revision = 3,
    )
    override val snapshots = MutableStateFlow(expected)

    fun assertUnchanged(expectedPreviewReads: Int) {
        check(mutations.get() == 0 && unexpectedReads.get() == 0)
        check(previewReads.get() == expectedPreviewReads)
        check(snapshots.value == expected)
    }

    override suspend fun refresh() = Unit
    override suspend fun operationReview(id: String, expectedRevision: Long): McpUiOperationReview {
        check(id == review.request.id && expectedRevision == review.request.revision)
        check(previewReads.incrementAndGet() == 1)
        return review
    }

    private fun forbidden(): McpUiOutcome {
        mutations.incrementAndGet()
        error("Capture-only fixture: actions are forbidden.")
    }

    override suspend fun setEnabled(enabled: Boolean, expectedRevision: Long) = forbidden()
    override suspend fun revokeBroker(id: String, expectedRevision: Long) = forbidden()
    override suspend fun saveConnection(id: String, expectedRevision: Long, name: String, policy: McpUiPolicy) = forbidden()
    override suspend fun revokeConnection(id: String, expectedRevision: Long) = forbidden()
    override suspend fun forgetConnection(id: String, expectedRevision: Long) = forbidden()
    override suspend fun allowNewAttempt(id: String, expectedRevision: Long, expectedFingerprint: String) = forbidden()
    override suspend fun approveConnection(id: String, expectedRevision: Long, name: String, policy: McpUiPolicy) = forbidden()
    override suspend fun denyConnection(id: String, expectedRevision: Long) = forbidden()
    override suspend fun approveOperation(id: String, expectedRevision: Long, fingerprint: String) = forbidden()
    override suspend fun denyOperation(id: String, expectedRevision: Long) = forbidden()
    override suspend fun approveBroker(nonce: String) = forbidden()
    override suspend fun denyBroker(nonce: String) = forbidden()
    override suspend fun operationBodyPage(id: String, expectedRevision: Long, fingerprint: String, cursor: String): McpUiBodyPage? {
        unexpectedReads.incrementAndGet()
        error("Capture-only fixture: no body paging is requested.")
    }
    override suspend fun brokerConsent(nonce: String): McpUiBrokerConsent? {
        unexpectedReads.incrementAndGet()
        error("Capture-only fixture: no broker consent is requested.")
    }
}
