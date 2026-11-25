package app.smallthings.email.visual

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewParent
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import kotlinx.coroutines.CompletableDeferred
import net.thunderbird.components.core.outcome.Outcome
import org.json.JSONObject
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
                val list = fragment.listView
                val appBar = requireNotNull(host.findViewById<View>(res("app_bar_layout")))
                fun position(key: String) = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
                fun row(key: String): View? = position(key).takeIf { it >= 0 }
                    ?.let(list::findViewHolderForAdapterPosition)?.itemView
                fun statusLabel(description: String): View? =
                    row("auto_select_folder")?.let { errorRecoveryLabel(it, string(description)) }
                fun settledList(): Boolean =
                    root.hasWindowFocus() && !list.isLayoutRequested && !list.isComputingLayout &&
                        !list.isAnimating && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                fun firstVisibleRow(): View? = (0 until list.childCount).asSequence().map(list::getChildAt)
                    .filter(::errorRecoveryVisible).minByOrNull { it.top }
                fun completeBounds(view: View?): Boolean {
                    if (view == null || !errorRecoveryVisible(view)) return false
                    val local = Rect()
                    val global = Rect()
                    val toolbar = Rect()
                    return view.getLocalVisibleRect(local) && local.width() == view.width && local.height() == view.height &&
                        view.getGlobalVisibleRect(global) && appBar.getGlobalVisibleRect(toolbar) && global.top >= toolbar.bottom
                }
                val retryLabel = string("special_folders_retry")
                fun retryTitle(): View? = row("retry_special_folders")?.let { errorRecoveryLabel(it, retryLabel) }
                fun retryTarget(): View? = retryTitle()?.let { label ->
                    generateSequence<ViewParent>(label.parent) { it.parent }.takeWhile { it !== list }
                        .filterIsInstance<View>().firstOrNull { it.isClickable && it.isEnabled }
                }
                fun fullFailureAction(): Boolean = completeBounds(statusLabel("special_folders_unavailable")) &&
                    completeBounds(row("retry_special_folders")) && completeBounds(retryTitle()) && completeBounds(retryTarget())
                fun viewport(stage: String): JSONObject {
                    fun bounds(view: View?): JSONObject {
                        val visible = Rect()
                        return JSONObject()
                            .put("width", view?.width ?: 0)
                            .put("height", view?.height ?: 0)
                            .put("visible", if (view?.getGlobalVisibleRect(visible) == true) visible.flattenToString() else JSONObject.NULL)
                    }
                    val first = firstVisibleRow()
                    return JSONObject()
                        .put("stage", stage)
                        .put("canScrollUp", list.canScrollVertically(-1))
                        .put("firstVisiblePosition", first?.let(list::getChildAdapterPosition) ?: -1)
                        .put("firstVisibleTop", first?.top ?: JSONObject.NULL)
                        .put("listPaddingTop", list.paddingTop)
                        .put("retryPosition", position("retry_special_folders"))
                        .put("list", bounds(list))
                        .put("toolbar", bounds(appBar))
                        .put("retryTile", bounds(row("retry_special_folders")))
                        .put("retryLabel", bounds(retryTitle()))
                        .put("retryTarget", bounds(retryTarget()))
                        .put("statusLabel", bounds(statusLabel("special_folders_unavailable") ?: statusLabel("special_folders_loading")))
                        .put("fullFailureAction", fullFailureAction())
                }
                fun reportViewport(viewport: JSONObject) {
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("folderRetryViewport", viewport.toString())
                    })
                }
                fun preference() = requireNotNull(fragment.findPreference<ListPreference>("auto_select_folder"))
                fun retry() = requireNotNull(fragment.findPreference<Preference>("retry_special_folders"))
                fun awaitStatus(description: String, expectedCalls: Int, retryVisible: Boolean) {
                    until("rendered Special Folders " + description) {
                        capture.onMain {
                            val expectedPosition = if (retryVisible) 0 else -1
                            val statusReady = if (retryVisible) {
                                // A clipped status row must still reach the first-failure capture.
                                preference().summary?.toString() == string(description)
                            } else {
                                statusLabel(description) != null
                            }
                            settledList() && calls.get() == expectedCalls && !preference().isEnabled &&
                                retry().isVisible == retryVisible && position("retry_special_folders") == expectedPosition &&
                                statusReady
                        }
                    }
                }

                awaitStatus("special_folders_loading", 1, retryVisible = false)
                capture.captureActivity(host, "settings-folders-loading")
                val loading = capture.onMain { viewport("loading-before-failure") }
                reportViewport(loading)
                check(!loading.getBoolean("canScrollUp") && loading.getInt("firstVisiblePosition") == 0) {
                    "Special Folders was not at the top before failure"
                }
                firstResult.complete(Unit)
                awaitStatus("special_folders_unavailable", 1, retryVisible = true)
                val firstFailure = capture.onMain { viewport("failure-before-capture") }
                reportViewport(firstFailure)
                // Preserve the first failed layout even if RecyclerView clipped the action.
                capture.captureActivity(host, "settings-folders-failed")
                val capturedFailure = capture.onMain { viewport("failure-after-capture") }
                reportViewport(capturedFailure)
                check(firstFailure.getBoolean("fullFailureAction") && capturedFailure.getBoolean("fullFailureAction")) {
                    "The Retry action and folder load error were not fully visible together at the first failure"
                }
                tap(host, root) {
                    retryTarget()?.takeIf { retry().isEnabled && fullFailureAction() }
                }
                awaitStatus("special_folders_loading", 2, retryVisible = false)
                capture.captureActivity(host, "settings-folders-retrying")
                retryResult.complete(Unit)
                until("loaded real folder choices") {
                    capture.onMain {
                        val target = row("auto_select_folder")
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
