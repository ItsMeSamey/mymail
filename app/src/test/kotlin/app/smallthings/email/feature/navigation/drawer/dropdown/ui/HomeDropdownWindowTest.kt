package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import assertk.assertions.isFalse
import assertk.assertions.isSameAs
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import java.time.Duration
import kotlinx.collections.immutable.persistentListOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h700dp-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeDropdownWindowTest {
    @Test fun folderChoicesReleaseTheirIndexOnDismissAndFailedAdmission() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val looper = shadowOf(Looper.getMainLooper())
        fun await(ready: () -> Boolean) {
            repeat(100) {
                if (ready()) return
                looper.idleFor(Duration.ofMillis(16))
            }
            assertThat(ready()).isTrue()
        }
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(false)
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Light) }
            controller.create()
            val anchor = View(activity)
            activity.setContentView(FrameLayout(activity).apply {
                addView(anchor, FrameLayout.LayoutParams(48, 48, Gravity.TOP or Gravity.START).apply { topMargin = 16 })
            })
            controller.start().postCreate(null).resume().postResume().visible()
            await { anchor.isAttachedToWindow && anchor.width > 0 }
            controller.windowFocusChanged(true)
            ShadowChoreographer.setPaused(true)

            val inbox = UnifiedDisplayFolder(FolderRole.INBOX, 0, 0)
            val archive = UnifiedDisplayFolder(FolderRole.ARCHIVE, 0, 0)
            val account = MailDisplayAccount(AccountIdFactory.create(), "Personal", "test@example.invalid", 0,
                hasAutoExpandFolder = false, unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
            val state = DrawerContract.State(accounts = persistentListOf(UnifiedDisplayAccount(0, 0, false), account),
                selectedAccountId = UnifiedAccountId, folders = persistentListOf(inbox, archive), selectedFolderId = inbox.folderId)
            val model = mock<DrawerViewModel>()
            val states = MutableStateFlow(state)
            whenever(model.state).thenReturn(states)
            val host = activity.findViewById<FrameLayout>(android.R.id.content)
            HomeFolderMenu(anchor, model).use { menu ->
                // The projection and its ID index now share the per-opening owner.
                val opening = HomeFolderMenu::class.java.getDeclaredField("opening").apply { isAccessible = true }
                fun retired() {
                    await { opening.get(menu) == null }
                    assertThat(host.childCount).isEqualTo(1)
                }
                fun overlay() = host.getChildAt(1) as ViewGroup
                fun open() {
                    menu.show()
                    System.getProperty("smallthingz.requireNativeMenu")?.let {
                        assertThat(menu.usesPortableMenu).isEqualTo(it.toBooleanStrict())
                    }
                    await { menu.isShowing && overlay().choiceFooterCommand().let { it.isFocusable && it.width > 0 } }
                    val wheel = overlay().getChildAt(1) as ViewGroup
                    assertThat((0 until wheel.childCount).count { wheel.getChildAt(it) is ViewGroup }).isEqualTo(2)
                }
                open()
                activity.onBackPressedDispatcher.onBackPressed()
                await { !menu.isShowing }
                retired()

                anchor.visibility = View.GONE
                menu.show()
                assertThat(menu.isShowing).isFalse()
                retired()
                anchor.visibility = View.VISIBLE

                open()
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                activity.onBackPressedDispatcher.onBackPressed()
                await { !menu.isShowing }
                verify(model).event(DrawerContract.Event.OnFolderClick(archive))
                retired()

                states.value = state.copy(selectedFolderId = archive.folderId)
                open()
                val wheel = overlay().getChildAt(1) as ViewGroup
                val rows = (0 until wheel.childCount).map(wheel::getChildAt)
                    .filterIsInstance<ViewGroup>().sortedBy { it.top }
                assertThat(rows.map { it.isSelected }).isEqualTo(listOf(true, false))
                assertThat(rows.first().getChildAt(rows.first().childCount - 1).visibility).isEqualTo(View.VISIBLE)
                assertThat(rows.first().createAccessibilityNodeInfo().isSelected).isTrue()
                recordHomeDropdownFrame(activity.window.decorView, "home-folder-reopened-360dp")
                val footer = overlay().choiceFooterCommand()
                assertThat(footer.performClick()).isTrue()
                footer.performClick() // Same retired control; no second action before deferred owner cleanup.
                verify(model).event(DrawerContract.Event.OnManageFoldersClick(account.id, UnifiedAccountId))
                retired()
            }
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(previousPause)
            ShadowChoreographer.setFrameDelay(previousDelay)
        }
    }

    @Test fun accountChoiceCommitsOnBackAndOutsideTapWhileFooterDiscardsIt() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val looper = shadowOf(Looper.getMainLooper())
        fun await(message: String, ready: () -> Boolean) {
            repeat(100) {
                if (ready()) return
                looper.idleFor(Duration.ofMillis(16))
            }
            assertThat(ready(), message).isTrue()
        }
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(false)
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Light) }
            controller.create()
            val anchor = View(activity)
            activity.setContentView(FrameLayout(activity).apply {
                addView(anchor, FrameLayout.LayoutParams(48, 48, Gravity.TOP or Gravity.START).apply { topMargin = 16 })
            })
            controller.start().postCreate(null).resume().postResume().visible()
            await("The actual account trigger must have a window") { anchor.isAttachedToWindow && anchor.width > 0 }
            controller.windowFocusChanged(true)
            ShadowChoreographer.setPaused(true)
            val host = activity.findViewById<FrameLayout>(android.R.id.content)
            val firstId = AccountIdFactory.create()
            val secondId = AccountIdFactory.create()
            val first = MailDisplayAccount(firstId, "Personal", "one@example.invalid", 0xff1565c0.toInt(),
                Avatar.Icon(firstId, "group"), hasAutoExpandFolder = false, unreadMessageCount = 4,
                starredMessageCount = 2, hasError = false)
            val second = first.copy(id = secondId, name = "Work", email = "two@example.invalid",
                avatar = Avatar.Monogram(secondId, "W"), unreadMessageCount = 0, starredMessageCount = 0)
            var state = DrawerContract.State(accounts = persistentListOf(first, second), selectedAccountId = firstId)
            val events = mutableListOf<DrawerContract.Event>()
            lateinit var menu: HomeAccountMenu
            var reopenFromFooter = false
            var replaceBeforeFooter = false
            val owner = app.smallthings.email.core.ui.theme.api.MailChoiceDropdown(anchor) { visible ->
                if (!visible && replaceBeforeFooter) {
                    replaceBeforeFooter = false
                    menu.show(state)
                }
            }
            menu = HomeAccountMenu(anchor, { state }, owner) {
                events.add(it)
                if (it == DrawerContract.Event.OnAddAccountClick && reopenFromFooter) {
                    reopenFromFooter = false
                    menu.show(state)
                }
            }
            anchor.setOnClickListener { menu.show(state) }
            fun overlay() = host.getChildAt(1) as ViewGroup
            fun footer() = overlay().choiceFooterCommand()
            fun open() {
                assertThat(anchor.performClick()).isTrue()
                assertThat(menu.isShowing, "The actual shared choice overlay must mount").isTrue()
                if (System.getProperty("smallthingz.requireNativeMenu") == "true") {
                    assertThat(menu.usesPortableMenu, "This qualification requires the native opening").isTrue()
                }
                await("The command row must finish opening") { menu.isShowing && footer().isFocusable && footer().width > 0 }
            }
            fun browse() {
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
            }
            try {
                open()
                val wheel = overlay().getChildAt(1) as ViewGroup
                val selected = (0 until wheel.childCount).map(wheel::getChildAt).filterIsInstance<ViewGroup>()
                    .single { it.isSelected }
                val avatar = (0 until selected.childCount).map(selected::getChildAt).filterIsInstance<NativeAvatarView>().single()
                assertThat(avatar.width > 0 && selected.width > anchor.width).isTrue()
                val circle = avatar.getChildAt(0) as ViewGroup
                assertThat(avatar.childCount).isEqualTo(1)
                assertThat(circle.getChildAt(0) is ImageView).isTrue()
                assertThat(avatar.importantForAccessibility).isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                val mark = selected.getChildAt(selected.childCount - 1)
                assertThat(mark.visibility).isEqualTo(View.GONE)
                assertThat(mark.measuredWidth).isEqualTo(0)
                assertThat(selected.createAccessibilityNodeInfo().isSelected).isTrue()
                assertThat(ViewCompat.getStateDescription(selected)).isEqualTo("4 unread, 2 starred")
                recordHomeDropdownFrame(activity.window.decorView, "home-account-default-360dp")
                browse()
                assertThat(events.isEmpty()).isTrue()
                val refreshed = first.copy(avatar = Avatar.Monogram(firstId, "P"), unreadMessageCount = 9)
                state = state.copy(accounts = persistentListOf(refreshed, second))
                menu.bind(state)
                assertThat(avatar.parent).isSameAs(selected)
                assertThat(avatar.childCount).isEqualTo(1)
                assertThat(avatar.getChildAt(0)).isSameAs(circle)
                assertThat(circle.childCount).isEqualTo(1)
                assertThat((circle.getChildAt(0) as TextView).text.toString()).isEqualTo("P")
                assertThat(mark.visibility).isEqualTo(View.GONE)
                assertThat(ViewCompat.getStateDescription(selected)).isEqualTo("9 unread, 2 starred")
                val pendingFooter = footer()
                activity.onBackPressedDispatcher.onBackPressed()
                pendingFooter.performClick() // The option already committed; its close animation is still pending.
                assertThat(events.toList()).isEqualTo(listOf(DrawerContract.Event.OnAccountClick(second)))
                await("Back must retire the overlay") { !menu.isShowing }

                open()
                browse()
                val scrim = overlay().getChildAt(0)
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(0L, 0L, action, 350f, 600f, 0)
                    try { assertThat(scrim.dispatchTouchEvent(event)).isTrue() } finally { event.recycle() }
                }
                assertThat(events.toList()).isEqualTo(List(2) { DrawerContract.Event.OnAccountClick(second) })
                await("Outside completion must retire the overlay") { !menu.isShowing }

                open()
                browse()
                val add = footer()
                assertThat(add.performClick()).isTrue()
                add.performClick()
                assertThat(menu.isShowing).isFalse()
                assertThat(events.toList()).isEqualTo(List(2) { DrawerContract.Event.OnAccountClick(second) } + DrawerContract.Event.OnAddAccountClick)

                val thirdId = AccountIdFactory.create()
                val third = second.copy(id = thirdId, name = "School", email = "three@example.invalid",
                    avatar = Avatar.Monogram(thirdId, "S"))
                state = state.copy(accounts = persistentListOf(first, second, third), selectedAccountId = secondId)
                open()
                val reopened = overlay().getChildAt(1) as ViewGroup
                val options = (0 until reopened.childCount).map(reopened::getChildAt)
                    .filterIsInstance<ViewGroup>().sortedBy { it.top }
                assertThat(options.map { it.createAccessibilityNodeInfo().contentDescription.toString() })
                    .isEqualTo(listOf("Work", "School", "Personal"))
                assertThat(options.map { it.isSelected }).isEqualTo(listOf(true, false, false))
                recordHomeDropdownFrame(activity.window.decorView, "home-account-reopened-360dp")
                menu.close()

                for (accounts in listOf(persistentListOf(first), persistentListOf())) {
                    state = state.copy(accounts = accounts, selectedAccountId = accounts.firstOrNull()?.id)
                    open()
                    assertThat(footer().performClick()).isTrue()
                    assertThat(menu.isShowing).isFalse()
                }
                assertThat(events.count { it == DrawerContract.Event.OnAddAccountClick }).isEqualTo(3)
                assertThat(events.count { it is DrawerContract.Event.OnAccountClick }).isEqualTo(2)

                state = state.copy(accounts = persistentListOf(first, second), selectedAccountId = firstId)
                open()
                val staleFooter = footer()
                replaceBeforeFooter = true
                assertThat(staleFooter.performClick()).isTrue()
                await("Replacement survives the old footer") {
                    menu.isShowing && footer() !== staleFooter && footer().isFocusable
                }
                assertThat(events.count { it == DrawerContract.Event.OnAddAccountClick }).isEqualTo(3)
                reopenFromFooter = true
                assertThat(footer().performClick()).isTrue()
                await("Deferred cleanup keeps the new opening usable") {
                    menu.isShowing && footer().isFocusable
                }
                assertThat(events.count { it == DrawerContract.Event.OnAddAccountClick }).isEqualTo(4)
                menu.close()

                val unified = UnifiedDisplayAccount(0, 0, false)
                state = state.copy(accounts = persistentListOf(unified, first), selectedAccountId = first.id)
                open()
                browse()
                activity.onBackPressedDispatcher.onBackPressed()
                assertThat(events.last()).isEqualTo(DrawerContract.Event.OnAccountClick(unified))
                await("Unified selection closes the opening") { !menu.isShowing }
                open()
                assertThat(footer().performClick()).isTrue()
                assertThat(events.count { it == DrawerContract.Event.OnAddAccountClick }).isEqualTo(5)

                val sameLabel = second.copy(name = first.name, email = first.email)
                state = state.copy(accounts = persistentListOf(first, sameLabel), selectedAccountId = first.id)
                open()
                browse()
                activity.onBackPressedDispatcher.onBackPressed()
                assertThat(events.last()).isEqualTo(DrawerContract.Event.OnAccountClick(sameLabel))
                await("Duplicate labels close after selecting the second UUID") { !menu.isShowing }

                open()
                browse()
                state = state.copy(accounts = persistentListOf(first))
                val before = events.size
                activity.onBackPressedDispatcher.onBackPressed()
                assertThat(events.size).isEqualTo(before)
                await("A removed target cannot dispatch") { !menu.isShowing }
                state = state.copy(accounts = persistentListOf(first, second), selectedAccountId = first.id)
                open()
                browse()
                state = state.copy(selectedAccountId = second.id)
                activity.onBackPressedDispatcher.onBackPressed()
                assertThat(events.size).isEqualTo(before)
                await("Back cannot deliver after the authoritative selection changed") { !menu.isShowing }
                open()
                state = state.copy(accounts = persistentListOf(second, first))
                footer().performClick()
                assertThat(events.size).isEqualTo(before)
                open()
                state = state.copy(accounts = persistentListOf(second.copy(unreadMessageCount = 44), first))
                footer().performClick()
                assertThat(events.size).isEqualTo(before + 1)

                // The live avatar changes after the chooser admitted the tap but before bind().
                open()
                val wasNative = menu.usesPortableMenu
                val count = events.size
                val invalid = first.copy(avatar = Avatar.Monogram(first.id, "X" + Char.MIN_HIGH_SURROGATE))
                state = state.copy(accounts = persistentListOf(second, invalid))
                footer().performClick()
                assertThat(events.size).isEqualTo(if (wasNative) count else count + 1)
                await("The invalidated opening must be retired") { !menu.isShowing }

                val raw = first.copy(name = "X" + Char.MIN_HIGH_SURROGATE)
                state = state.copy(accounts = persistentListOf(raw, second), selectedAccountId = second.id)
                menu.show(state)
                assertThat(menu.isShowing).isTrue()
                assertThat(menu.usesPortableMenu).isFalse()
                await("The lossless Kotlin fallback must expose the original name") {
                    val wheel = overlay().getChildAt(1) as ViewGroup
                    (0 until wheel.childCount).map(wheel::getChildAt).any { it.createAccessibilityNodeInfo().contentDescription == raw.name }
                }
                browse()
                activity.onBackPressedDispatcher.onBackPressed()
                assertThat(events.last()).isEqualTo(DrawerContract.Event.OnAccountClick(raw))
                await("The fallback releases after selection") { !menu.isShowing }
                state = state.copy(accounts = persistentListOf(first, first.copy(name = "Duplicate identity")))
                menu.show(state)
                assertThat(menu.isShowing).isFalse()

            } finally {
                menu.close()
            }
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(previousPause)
            ShadowChoreographer.setFrameDelay(previousDelay)
        }
    }
    @Test
    @Config(sdk = [28], qualifiers = "ar-ldrtl-w360dp-h700dp-mdpi")
    fun localizedPortableRowsResolveAndroidResourcesAndRestoreRawTextOnRefusal() {
        org.junit.Assume.assumeTrue(System.getProperty("smallthingz.requireNativeMenu") == "true")
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val a = MailDisplayAccount(AccountIdFactory.create(), "بريد 📩", "א@example.invalid", 0,
            hasAutoExpandFolder = false, unreadMessageCount = 1001, starredMessageCount = 2, hasError = false)
        val b = a.copy(id = AccountIdFactory.create(), email = "ب@example.invalid")
        val unified = UnifiedDisplayAccount(0, 0, false)
        val state = DrawerContract.State(accounts = persistentListOf(unified, a, b), selectedAccountId = b.id)
        assertThat(org.smallthingz.ui.NativeUi.hasComponent(org.smallthingz.ui.NativeUi.HOME)).isTrue()
        PortableAccountOpening().use { opening ->
            assertThat(opening.project(state)).isEqualTo(org.smallthingz.ui.NativeAccountMenu.REFRESH)
            assertThat(opening.ids).isEqualTo(listOf(b.id, unified.id, a.id))
            assertThat(opening.label(context, a.id)).isEqualTo(context.getString(R.string.home_manage_account_label, a.name, a.email))
            assertThat(opening.label(context, unified.id)).isEqualTo(context.getString(R.string.integrated_inbox_title))
            val bad = a.copy(name = "X" + Char.MIN_HIGH_SURROGATE)
            assertThat(opening.project(state.copy(accounts = persistentListOf(bad)))).isEqualTo(org.smallthingz.ui.NativeAccountMenu.BAD_TEXT)
            assertThat(context.accountLabel(bad, listOf(bad))).isEqualTo(bad.name)
        }
    }

}
