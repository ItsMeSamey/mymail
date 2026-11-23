package app.smallthings.email.feature.mcp.fixture

import app.smallthings.email.feature.mcp.backend.MailAccess
import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.backend.MailAddress
import app.smallthings.email.feature.mcp.backend.MailBackend
import app.smallthings.email.feature.mcp.backend.MailBodyFormat
import app.smallthings.email.feature.mcp.backend.MailCommitGate
import app.smallthings.email.feature.mcp.backend.MailContent
import app.smallthings.email.feature.mcp.backend.MailDraftContent
import app.smallthings.email.feature.mcp.backend.MailFolder
import app.smallthings.email.feature.mcp.backend.MailIdentity
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.MailMutationReceipt
import app.smallthings.email.feature.mcp.backend.MailOperationSummary
import app.smallthings.email.feature.mcp.backend.MailPage
import app.smallthings.email.feature.mcp.backend.MailQuery
import app.smallthings.email.feature.mcp.backend.MailSummary
import app.smallthings.email.feature.mcp.backend.MailTarget
import app.smallthings.email.feature.mcp.backend.PreparedMailOperation
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay

/** Entirely memory-backed. Never instantiates a store, controller, socket or account authenticator. */
internal class SyntheticMailBackend : MailBackend {
    val writes = AtomicInteger()
    val reads = AtomicInteger()
    @Volatile var delayAccounts = false

    override suspend fun listAccounts(access: MailAccess): List<MailAccount> {
        reads.incrementAndGet()
        if (delayAccounts) delay(6_000)
        return listOf(ACCOUNT, OTHER_ACCOUNT).filter { it.id in access.accountIds }
    }

    override suspend fun describeTarget(access: MailAccess, key: MailKey): MailTarget {
        scoped(access, key.accountId)
        check(key == KEY)
        return MailTarget("Synthetic", "Drafts", "Synthetic fixture")
    }

    override suspend fun listFolders(access: MailAccess, accountId: String): List<MailFolder> {
        scoped(access, accountId)
        reads.incrementAndGet()
        return listOf(MailFolder(1, "Drafts", "DRAFTS", 0))
    }

    override suspend fun search(access: MailAccess, accountId: String, query: MailQuery): MailPage =
        error("Not part of Binder fixture")

    override suspend fun read(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailContent {
        scoped(access, key.accountId)
        check(key == KEY && offset == 0 && limit > BODY.length)
        reads.incrementAndGet()
        return MailContent(
            MailSummary(KEY, 1, "Synthetic fixture", listOf(SENDER), listOf(RECIPIENT), 0, false, false, false),
            emptyList(), emptyList(), BODY, MailBodyFormat.PLAIN, 0, null, true, VERSION, emptyList(),
        )
    }

    override suspend fun readDraft(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailDraftContent =
        error("Not part of Binder fixture")

    override suspend fun prepare(access: MailAccess, mutation: MailMutation): PreparedMailOperation {
        scoped(access, mutation.accountId)
        check(mutation is MailMutation.SendDraft && mutation.key == KEY && mutation.expectedVersion == VERSION)
        return PreparedMailOperation(
            mutation, FINGERPRINT,
            MailOperationSummary(
                "send", ACCOUNT_ID, "Synthetic fixture", listOf(RECIPIENT), KEY,
                from = SENDER, to = listOf(RECIPIENT), body = BODY,
            ),
            VERSION, FINGERPRINT, FINGERPRINT, null,
        )
    }

    override suspend fun execute(
        access: MailAccess,
        prepared: PreparedMailOperation,
        commitGate: MailCommitGate,
    ): MailMutationReceipt {
        scoped(access, prepared.summary.accountId)
        return commitGate.commit(prepared.fingerprint) {
            writes.incrementAndGet()
            MailMutationReceipt("queued", outboxMessageId = 42)
        }
    }

    private fun scoped(access: MailAccess, accountId: String) {
        check(access.accountIds == setOf(ACCOUNT_ID) && accountId == ACCOUNT_ID)
    }

    companion object {
        const val ACCOUNT_ID = "binder-fixture-account"
        const val OTHER_ACCOUNT_ID = "binder-other-account"
        const val VERSION = "synthetic-v1"
        const val BODY = "Only synthetic fixture data."
        val FINGERPRINT = "a".repeat(64)
        val KEY = MailKey(ACCOUNT_ID, 1, 1)
        val SENDER = MailAddress("sender@example.invalid")
        val RECIPIENT = MailAddress("recipient@example.invalid")
        val ACCOUNT = MailAccount(ACCOUNT_ID, "Synthetic", SENDER.email, listOf(MailIdentity(0, SENDER)))
        val OTHER_ACCOUNT = MailAccount(
            OTHER_ACCOUNT_ID, "Excluded", "excluded@example.invalid",
            listOf(MailIdentity(0, MailAddress("excluded@example.invalid"))),
        )
    }
}
