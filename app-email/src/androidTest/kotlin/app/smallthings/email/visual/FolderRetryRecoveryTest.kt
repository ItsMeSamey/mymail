package app.smallthings.email.visual

import android.content.Intent
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import kotlinx.coroutines.CompletableDeferred
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class FolderRetryRecoveryTest {
    @Test
    fun rendersLoadingFailureAndExplicitRetry() = MailBehaviorFixture.run("settings-folder-error-retry") {
        requireOfflineRecoveryFixture(context)
        val koin = GlobalContext.get()
        val real = koin.get<RemoteFolderQueryRepository>()
        val firstResult = CompletableDeferred<Unit>()
        val retryResult = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val scoped = object : RemoteFolderQueryRepository {
            override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
                if (accountId != first.accountId) return real.getAllByAccountId(accountId)
                return when (calls.incrementAndGet()) {
                    1 -> {
                        firstResult.await()
                        Outcome.failure(
                            FolderError.FailedToQueryDatabase(
                                message = "Synthetic folder query failure.",
                                throwable = IllegalStateException("Synthetic database failure."),
                            ),
                        )
                    }
                    2 -> {
                        retryResult.await()
                        real.getAllByAccountId(accountId)
                    }
                    else -> error("Unexpected repeat query for the owned folder fixture.")
                }
            }
        }
        val accountBefore = requireNotNull(manager.findById(first.accountId)).autoExpandFolderId
        val neighborBefore = requireNotNull(manager.findById(second)).autoExpandFolderId
        check(accountBefore == first.inboxFolderId)
        capture.onMain { koin.declare<RemoteFolderQueryRepository>(scoped, allowOverride = true) }
        try {
            val host = launch(Intent(context, AccountSettingsActivity::class.java)
                .putExtra("accountUuid", first.accountId.toString())
                .putExtra("startScreen", "folders")) as FragmentActivity
            try {
                val root = host.window.decorView
                lateinit var fragment: PreferenceFragmentCompat
                until("focused Special Folders page") {
                    capture.onMain {
                        val screen = host.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>()
                            .singleOrNull { it.isVisible && it.listView.isLaidOut }
                        if (!root.hasWindowFocus() || screen == null) return@onMain false
                        fragment = screen
                        true
                    }
                }
                fun row(key: String, scroll: Boolean): View? {
                    val list = fragment.listView
                    val index = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
                    if (index < 0) return null
                    val current = list.findViewHolderForAdapterPosition(index)?.itemView
                    if (!scroll || current?.let(::errorRecoveryVisible) == true) return current
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
                    return null
                }
                fun preference() = requireNotNull(fragment.findPreference<ListPreference>("auto_select_folder"))
                fun retry() = requireNotNull(fragment.findPreference<Preference>("retry_special_folders"))
                fun awaitStatus(description: String, expectedCalls: Int, retryVisible: Boolean) {
                    until("rendered Special Folders " + description) {
                        capture.onMain {
                            val target = row("auto_select_folder", scroll = true)
                            calls.get() == expectedCalls && !preference().isEnabled && retry().isVisible == retryVisible &&
                                target?.let { errorRecoveryLabel(it, string(description)) } != null
                        }
                    }
                }

                awaitStatus("special_folders_loading", 1, retryVisible = false)
                capture.captureActivity(host, "settings-folders-loading")
                firstResult.complete(Unit)
                awaitStatus("special_folders_unavailable", 1, retryVisible = true)
                // The Retry row comes first. Capture it with the nearest affected folder rows below.
                val retryLabel = string("special_folders_retry")
                until("rendered accessible Retry") {
                    capture.onMain {
                        val tile = row("retry_special_folders", scroll = true) ?: return@onMain false
                        errorRecoveryLabel(tile, retryLabel) != null && retry().isEnabled
                    }
                }
                capture.captureActivity(host, "settings-folders-failed")
                tap(host, root) { row("retry_special_folders", scroll = false) }
                awaitStatus("special_folders_loading", 2, retryVisible = false)
                capture.captureActivity(host, "settings-folders-retrying")
                retryResult.complete(Unit)
                until("loaded real folder choices") {
                    capture.onMain {
                        val target = row("auto_select_folder", scroll = true)
                        preference().isEnabled && !retry().isVisible && preference().entryValues.size > 1 &&
                            preference().value == "MANUAL|" + first.inboxFolderId &&
                            target?.let(::errorRecoveryVisible) == true
                    }
                }
                capture.captureActivity(host, "settings-folders-recovered")
                check(calls.get() == 2)
                check(requireNotNull(manager.findById(first.accountId)).autoExpandFolderId == accountBefore)
                check(requireNotNull(manager.findById(second)).autoExpandFolderId == neighborBefore)
            } finally {
                firstResult.complete(Unit)
                retryResult.complete(Unit)
                finish(host)
            }
        } finally {
            capture.onMain {
                val replacement = koin.get<RemoteFolderQueryRepository>()
                koin.declare<RemoteFolderQueryRepository>(real, allowOverride = true)
                check(replacement === scoped)
            }
        }
    }
}
