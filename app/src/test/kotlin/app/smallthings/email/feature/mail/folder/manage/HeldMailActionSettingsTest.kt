package app.smallthings.email.legacy.ui.managefolders

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.activity.WireReopenApplication
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingSetFlag
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeMaterialButtonView

@RunWith(RobolectricTestRunner::class)
@Config(application = WireReopenApplication::class, sdk = [35], qualifiers = "w411dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class HeldMailActionSettingsTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun folderSettingsConfirmsOnlyTheSelectedHeldAction() = confirmSelectedAction(emptyTrash = false)

    @Test fun folderSettingsConfirmsUnreadableEmptyTrashWithoutChangingTheOtherRow() = confirmSelectedAction(emptyTrash = true)

    private fun confirmSelectedAction(emptyTrash: Boolean) {
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val graph = GlobalContext.get()
        val accounts = graph.get<LegacyAccountManager>()
        val account = graph.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = "review@example.invalid", identities = listOf(Identity(email = "review@example.invalid")),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            isFinishedSetup = false)
        val folder = runBlocking {
            accounts.create(account)
            val store = graph.get<MessageStoreManager>().getMessageStore(account.id)
            val id = store.createFolders(listOf(CreateFolderInfo("INBOX", "Inbox", FolderType.INBOX,
                FolderSettings(25, true, false, false, false, false)))).single()
            checkNotNull(accounts.update(account.id) { it.copy(isFinishedSetup = true, inboxFolderId = id) })
            id
        }
        val local = graph.get<LocalStoreProvider>().getInstance(account.id)
        for (uid in if (emptyTrash) listOf("41") else listOf("41", "42")) local.addPendingCommand(PendingSetFlag.create(folder, true, Flag.SEEN,
            listOf(uid)).apply { needsReview = true })
        if (emptyTrash) {
            val data = """{"folderId":$folder,"folderServerId":"INBOX","mailboxScope":{"future":true}}"""
            local.database.execute(true) {
                it.execSQL("INSERT INTO pending_commands(command, data) VALUES('empty_trash', ?)", arrayOf(data))
            }
        }
        val ids = local.pendingCommands.map { it.databaseId }
        val intent = ManageFoldersActivity.folderSettingsIntent(app, account.id, folder, singleFolder = true)
        Robolectric.buildActivity(ManageFoldersActivity::class.java, intent).setup().visible().use { owner ->
            owner.windowFocusChanged(true)
            val host = owner.get()
            val navigation = host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            fun page() = navigation.childFragmentManager.primaryNavigationFragment as? FolderSettingsFragment
            fun group() = page()?.findPreference<PreferenceCategory>("queued_actions_review")
            await("two visible held actions") { group()?.preferenceCount == 2 && group()?.isVisible == true }
            val selected = ids.last()
            val row = checkNotNull(page()?.findPreference<Preference>("held_action_$selected"))
            if (emptyTrash) {
                assertThat(row.title.toString().contains(host.getString(R.string.held_empty_trash))).isTrue()
                assertThat(row.summary.toString()).isEqualTo(host.getString(R.string.held_empty_unreadable))
            } else {
                assertThat(row.summary.toString().contains("42")).isTrue()
            }
            val wasPaused = ShadowChoreographer.isPaused()
            val oldDelay = ShadowChoreographer.getFrameDelay()
            try {
                ShadowChoreographer.setPaused(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                row.performClick()
                fun confirmation() = page()?.parentFragmentManager?.findFragmentByTag("discard_held_command") as? ConfirmationDialogFragment
                await("resumed registered confirmation") {
                    confirmation()?.let { it.isResumed && it.dialog?.isShowing == true &&
                        it.dialog?.window?.decorView?.isAttachedToWindow == true } == true
                }
                assertThat(local.pendingCommands.map { it.databaseId }).isEqualTo(ids)
                val dialog = checkNotNull(confirmation()?.dialog as? NativeActionSheet)
                val decor = checkNotNull(dialog.window).decorView as ViewGroup
                // A Dialog owns a second ViewRoot. ActivityController only focused the Activity's root.
                val root = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
                val registered: ShadowViewRootImpl = Shadow.extract(root)
                registered.callDispatchResized()
                owner.windowFocusChanged(false)
                registered.callWindowFocusChanged(true)
                fun admission() = "resumed=${confirmation()?.isResumed}, showing=${dialog.isShowing}, " +
                    "focus=${dialog.hasCurrentWindowFocus}, accepts=${dialog.acceptsContentActions}, " +
                    "visible=${decor.isShown}/${decor.windowVisibility}, size=${decor.width}x${decor.height}"
                await("foreground confirmation admits native content", ::admission) {
                    confirmation()?.isResumed == true && dialog.hasCurrentWindowFocus && dialog.acceptsContentActions &&
                        decor.isShown && decor.windowVisibility == View.VISIBLE
                }
                val discard = decor.descendants.filterIsInstance<NativeMaterialButtonView>().single {
                    it.label.getText() == host.getString(R.string.held_action_discard)
                }
                await("enabled and laid-out Discard button", ::admission) {
                    discard.isEnabled && discard.isShown && discard.width > 0 && discard.height > 0 && discard.hasWindowFocus()
                }
                assertThat(discard.performClick()).isTrue()
                await("Discard confirmation finished dismissing", ::admission) { !dialog.isShowing }
                owner.windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setFrameDelay(oldDelay)
                ShadowChoreographer.setPaused(wasPaused)
            }
            fun pendingIds() = local.pendingCommands.map { it.databaseId }
            await("SQLite retained only the unselected command", { "pending IDs=${pendingIds()}, expected=${ids.take(1)}" }) {
                pendingIds() == ids.take(1)
            }
            await("Folder Settings refreshed the review category", { "rows=${group()?.preferenceCount}, pending IDs=${pendingIds()}" }) {
                group()?.preferenceCount == 1
            }
            assertThat(checkNotNull(group()).getPreference(0).key).isEqualTo("held_action_${ids.first()}")
        }
    }

    private fun await(stage: String, details: () -> String = { "" }, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            Thread.sleep(2)
        }
        if (!condition()) throw AssertionError("Timed out awaiting $stage. ${details()}")
    }
}
