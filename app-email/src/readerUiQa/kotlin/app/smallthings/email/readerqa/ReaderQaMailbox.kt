package app.smallthings.email.readerqa

import app.smallthings.email.android.BuildConfig
import android.content.Context
import android.content.res.AssetManager
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.withConcreteClientIdentity
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.context.GlobalContext

@OptIn(ExperimentalUuidApi::class)
internal val readerQaAccountId = AccountId(Uuid.parse("9055bbcc-2841-43ea-8747-b519a5ce5df9"))

internal const val ALPHA_UID = "reader-qa-alpha-note"
internal const val READER_QA_VALIDATION_PACKAGE = "app.smallthings.email.readerqa.validation832e"
private const val ARCHIVE = "archive"
private const val INBOX = "inbox"
private const val ADDRESS = "reader@example.invalid"
private const val NAME = "Reader QA"
private const val PLAIN_UID = "reader-qa-plain"
private const val HTML_UID = "reader-qa-html"
private const val RECOVERY_PREFIX = "reader-qa-recovery-"
private const val RECOVERY_SETTING = "readerQaRecovery"
private const val FAIL_ONCE = "fail:"
private const val READY = "ready:"
private val authoredFixtureIds = setOf(
    "card-no-scheme",
    "card-sender-meta",
    "card-sender-meta-media",
    "remote-image",
    "cid-isolation-a",
    "cid-isolation-b",
    "rtl-plain",
    "rtl-newsletter",
) + if (BuildConfig.READER_QA_PACKAGE == READER_QA_VALIDATION_PACKAGE) {
    setOf("forwarded-plain", "block-spacing")
} else {
    emptySet()
}
private val recoveryId = Regex("${RECOVERY_PREFIX}[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
internal fun isReaderQaRecovery(uid: String) = recoveryId.matches(uid)

private val server = ServerSettings(
    type = "demo",
    host = "reader-qa.example.invalid",
    port = 1,
    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
    authenticationType = AuthType.NONE,
    username = "",
    password = null,
    clientCertificateAlias = null,
)
private val incomingServer = server.withConcreteClientIdentity()

internal object ReaderQaMailbox {
    private val preparation = Mutex()

    suspend fun hasPreparedAccount(): Boolean = preparation.withLock {
        GlobalContext.get().get<LegacyAccountManager>().findAll().singleOrNull()?.let {
            isOwnedAccount(it) && it.isFinishedSetup
        } == true
    }

    suspend fun prepare(failFirst: Boolean, archive: Boolean): Long = preparation.withLock {
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val accounts = manager.findAll()
        check(accounts.size <= 1 && accounts.all(::isOwnedAccount))
        if (accounts.isEmpty()) {
            val initial = LegacyAccount(
                id = readerQaAccountId,
                name = NAME,
                email = ADDRESS,
                profile = ProfileDto(
                    id = readerQaAccountId,
                    name = NAME,
                    color = 0xff4b6cb7.toInt(),
                    avatar = AvatarDto(readerQaAccountId, AvatarTypeDto.MONOGRAM, "RQ", null, null),
                ),
                incomingServerSettings = incomingServer,
                outgoingServerSettings = server,
                identities = emptyList(),
            )
            val account = koin.get<AccountDefaultsProvider>().applyDefaults(initial).copy(
                automaticCheckIntervalMinutes = -1,
                folderSyncMode = FolderMode.NONE,
                folderPushMode = FolderMode.NONE,
                maxPushFolders = 0,
                isNotifyNewMail = false,
                isNotifySelfNewMail = false,
                isNotifySync = false,
                isUploadSentMessages = false,
                showPictures = ShowPictures.NEVER,
                displayCount = 25,
                isFinishedSetup = false,
                identities = listOf(Identity(name = NAME, email = ADDRESS)),
                senderName = NAME,
                oAuthState = null,
                openPgpProvider = null,
            )
            manager.create(account)
        }
        check(isOwnedAccount(checkNotNull(manager.findById(readerQaAccountId))))
        koin.get<SpecialLocalFoldersCreator>().createSpecialLocalFolders(readerQaAccountId)
        val backend = koin.get<BackendManager>().getBackend(readerQaAccountId) as ReaderQaBackend
        backend.refreshFolderList()
        val assets = koin.get<Context>().assets
        val store = koin.get<LocalStoreProvider>().getInstance(readerQaAccountId)
        val folder = store.getFolder(INBOX)
        folder.open()
        val inboxId = folder.databaseId
        check(inboxId > 0 && folder.serverId == INBOX && folder.type == FolderType.INBOX)
        val selectedId = if (archive) {
            val selected = store.getFolder(ARCHIVE)
            selected.open()
            check(selected.databaseId > 0 && selected.databaseId != inboxId && selected.serverId == ARCHIVE &&
                selected.type == FolderType.ARCHIVE)
            backend.prepareArchive(assets)
            selected.databaseId
        } else {
            backend.prepareInbox(failFirst, assets)
            inboxId
        }
        checkNotNull(
            manager.update(readerQaAccountId) {
                check(isOwnedAccount(it))
                it.copy(
                    inboxFolderId = inboxId,
                    autoExpandFolderId = inboxId,
                    lastFolderListRefreshTime = System.currentTimeMillis(),
                    isFinishedSetup = true,
                )
            },
        )
        selectedId
    }

    private fun isOwnedAccount(account: LegacyAccount): Boolean =
        account.id == readerQaAccountId && account.name == NAME && account.email == ADDRESS &&
            account.profile.avatar.avatarImageUri == null &&
            account.identities.isNotEmpty() && account.identities.all { it.email == ADDRESS } &&
            account.incomingServerSettings == incomingServer && account.outgoingServerSettings == server &&
            account.oAuthState == null && account.openPgpProvider == null && !account.isNotifyNewMail &&
            !account.isNotifySync && account.automaticCheckIntervalMinutes == -1 &&
            account.folderSyncMode == FolderMode.NONE && account.folderPushMode == FolderMode.NONE
}

internal class ReaderQaBackend(
    private val storage: BackendStorage,
) : Backend by DemoBackend(storage) {
    private val inboxLock = Mutex()

    suspend fun prepareArchive(assets: AssetManager) = inboxLock.withLock {
        val archive = storage.getFolder(ARCHIVE)
        val existing = archive.getMessageServerIds()
        check(existing.all { it == ALPHA_UID })
        if (ALPHA_UID !in existing) {
            check(!archive.isMessagePresent(ALPHA_UID))
            val message = assets.open("reader-fixtures/alpha-note.eml").use { MimeMessage.parseMimeMessage(it, false) }
            message.uid = ALPHA_UID
            message.setFlag(Flag.SEEN, true)
            archive.saveMessage(message, MessageDownloadState.FULL)
        }
        check(archive.getMessageServerIds().singleOrNull() == ALPHA_UID && archive.isMessagePresent(ALPHA_UID))
        val flags = archive.getMessageFlags(ALPHA_UID)
        check(Flag.X_DOWNLOADED_FULL in flags && Flag.X_DOWNLOADED_PARTIAL !in flags && Flag.DELETED !in flags)
        archive.setMoreMessages(BackendFolder.MoreMessages.FALSE)
    }

    suspend fun prepareInbox(failFirst: Boolean, assets: AssetManager) = inboxLock.withLock {
        val inbox = storage.getFolder(INBOX)
        val existing = inbox.getMessageServerIds()
        check(existing.all { it == PLAIN_UID || it == HTML_UID || it in authoredFixtureIds || recoveryId.matches(it) })

        if (PLAIN_UID !in existing) {
            inbox.saveMessage(
                fixtureMail(PLAIN_UID, "Plain text sample", 12, plainBody),
                MessageDownloadState.FULL,
            )
        }
        if (HTML_UID !in existing) {
            inbox.saveMessage(
                fixtureMail(HTML_UID, "HTML sample", 11, htmlBody, "text/html"),
                MessageDownloadState.FULL,
            )
        }

        for (fixtureId in authoredFixtureIds) {
            if (fixtureId in existing) continue
            val message = assets.open("reader-fixtures/$fixtureId.eml").use { input ->
                MimeMessage.parseMimeMessage(input, false)
            }
            message.uid = fixtureId
            inbox.saveMessage(message, MessageDownloadState.FULL)
        }

        val uid = RECOVERY_PREFIX + UUID.randomUUID().toString()
        inbox.saveMessage(recoveryMessage(uid, ""), MessageDownloadState.ENVELOPE)
        val mode = if (failFirst) FAIL_ONCE else READY
        inbox.setFolderExtraString(RECOVERY_SETTING, mode + uid)
        val retired = existing.filter(recoveryId::matches)
        if (retired.isNotEmpty()) inbox.destroyMessages(retired)
        inbox.setMoreMessages(BackendFolder.MoreMessages.FALSE)
    }

    override fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener) {
        val count = storage.getFolder(folderServerId).getMessageServerIds().size
        listener.syncStarted(folderServerId)
        listener.syncHeadersFinished(folderServerId, count, 0)
        listener.syncFinished(folderServerId)
    }

    override fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) {
        if (folderServerId != INBOX || !recoveryId.matches(messageServerId)) {
            throw MessagingException("Synthetic message unavailable")
        }
        runBlocking {
            delay(1_200L)
            inboxLock.withLock {
                val inbox = storage.getFolder(INBOX)
                when (inbox.getFolderExtraString(RECOVERY_SETTING)) {
                    FAIL_ONCE + messageServerId -> {
                        inbox.setFolderExtraString(RECOVERY_SETTING, READY + messageServerId)
                        throw MessagingException("Synthetic reader failure")
                    }
                    READY + messageServerId -> {
                        if (!inbox.isMessagePresent(messageServerId)) {
                            throw MessagingException("Synthetic message unavailable")
                        }
                        val message = recoveryMessage(
                            messageServerId,
                            "The synthetic message recovered after a local request.",
                        )
                        message.setFlag(Flag.SEEN, Flag.SEEN in inbox.getMessageFlags(messageServerId))
                        inbox.saveMessage(message, MessageDownloadState.FULL)
                    }
                    else -> throw MessagingException("Synthetic message unavailable")
                }
            }
        }
    }

    override fun sendMessage(message: Message) {
        throw MessagingException("Sending is unavailable in reader QA")
    }
}

private fun recoveryMessage(uid: String, body: String) = fixtureMail(uid, "Recovery sample", 10, body)

private fun fixtureMail(uid: String, subject: String, hour: Int, body: String, type: String = "text/plain"): MimeMessage {
    val source = listOf(
        "From: Offline Samples <samples@example.invalid>",
        "To: $ADDRESS",
        "Subject: $subject",
        "Date: Tue, 1 Jan 2030 $hour:00:00 +0000",
        "Message-ID: <$uid@example.invalid>",
        "MIME-Version: 1.0",
        "Content-Type: $type; charset=utf-8",
        "",
        body,
    ).joinToString("\r\n")
    return source.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
}

private val plainBody = listOf(
    "The first paragraph has a visible margin on both sides of the reader.",
    "The second paragraph wraps at the same width when this message is opened from the list or reached by swiping.",
    "End of the plain text sample.",
).joinToString("\r\n\r\n")

private val htmlBody = """
    <html><head><style media="screen">/* blank */</style><style></style></head><body>
    <p>The first paragraph has a visible margin on both sides of the reader.</p>
    <p>The second paragraph wraps at the same width when this message is opened from the list or reached by swiping.</p>
    <p><strong>End of the HTML sample.</strong></p>
    </body></html>
""".trimIndent()
