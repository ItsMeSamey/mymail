package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
import smallthingz.ui.components.NativeDropdown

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
                val field = HomeFolderMenu::class.java.getDeclaredField("options").apply { isAccessible = true }
                fun optionCount() = (field.get(menu) as Map<*, *>).size
                fun overlay() = host.getChildAt(1) as ViewGroup
                fun open() {
                    menu.show()
                    await { menu.isShowing && overlay().choiceFooterCommand().let { it.isFocusable && it.width > 0 } }
                    assertThat(optionCount()).isEqualTo(2)
                }
                open()
                activity.onBackPressedDispatcher.onBackPressed()
                await { !menu.isShowing }
                assertThat(optionCount()).isEqualTo(0)

                anchor.visibility = View.GONE
                menu.show()
                assertThat(menu.isShowing).isFalse()
                assertThat(optionCount()).isEqualTo(0)
                anchor.visibility = View.VISIBLE

                open()
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                activity.onBackPressedDispatcher.onBackPressed()
                await { !menu.isShowing }
                verify(model).event(DrawerContract.Event.OnFolderClick(archive))
                assertThat(optionCount()).isEqualTo(0)

                states.value = state.copy(selectedFolderId = archive.folderId)
                open()
                val wheel = overlay().getChildAt(1) as ViewGroup
                val rows = (0 until wheel.childCount).map(wheel::getChildAt)
                    .filterIsInstance<NativeDropdown<*>>().sortedBy { it.translationY }
                assertThat(rows.map { it.isSelected }).isEqualTo(listOf(true, false))
                assertThat(rows.first().getChildAt(2).visibility).isEqualTo(View.VISIBLE)
                assertThat(rows.first().createAccessibilityNodeInfo().isSelected).isTrue()
                recordHomeDropdownFrame(activity.window.decorView, "home-folder-reopened-360dp")
                assertThat(overlay().choiceFooterCommand().performClick()).isTrue()
                verify(model).event(DrawerContract.Event.OnManageFoldersClick(account.id, UnifiedAccountId))
                assertThat(optionCount()).isEqualTo(0)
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
            val menu = HomeAccountMenu(anchor, { state }) { events.add(it) }
            anchor.setOnClickListener { menu.show(state) }
            fun overlay() = host.getChildAt(1) as ViewGroup
            fun footer() = overlay().choiceFooterCommand()
            fun open() {
                assertThat(anchor.performClick()).isTrue()
                assertThat(menu.isShowing, "The actual shared choice overlay must mount").isTrue()
                await("The command row must finish opening") { menu.isShowing && footer().isFocusable && footer().width > 0 }
            }
            fun browse() {
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                assertThat(overlay().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
            }
            try {
                open()
                val wheel = overlay().getChildAt(1) as ViewGroup
                val selected = (0 until wheel.childCount).map(wheel::getChildAt).filterIsInstance<NativeDropdown<*>>()
                    .single { it.isSelected }
                val avatar = (0 until selected.childCount).map(selected::getChildAt).filterIsInstance<NativeAvatarView>().single()
                assertThat(avatar.width > 0 && selected.width > anchor.width).isTrue()
                val mark = selected.getChildAt(2)
                assertThat(mark.visibility).isEqualTo(View.GONE)
                assertThat(mark.measuredWidth).isEqualTo(0)
                assertThat(selected.createAccessibilityNodeInfo().isSelected).isTrue()
                assertThat(ViewCompat.getStateDescription(selected)).isEqualTo("4 unread, 2 starred")
                recordHomeDropdownFrame(activity.window.decorView, "home-account-default-360dp")
                browse()
                assertThat(events.isEmpty()).isTrue()
                state = state.copy(accounts = persistentListOf(first.copy(unreadMessageCount = 9), second))
                menu.bind(state)
                assertThat(avatar.parent).isSameAs(selected)
                assertThat(ViewCompat.getStateDescription(selected)).isEqualTo("9 unread, 2 starred")
                activity.onBackPressedDispatcher.onBackPressed()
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
                assertThat(footer().performClick()).isTrue()
                assertThat(menu.isShowing).isFalse()
                assertThat(events.toList()).isEqualTo(List(2) { DrawerContract.Event.OnAccountClick(second) } + DrawerContract.Event.OnAddAccountClick)

                val thirdId = AccountIdFactory.create()
                val third = second.copy(id = thirdId, name = "School", email = "three@example.invalid",
                    avatar = Avatar.Monogram(thirdId, "S"))
                state = state.copy(accounts = persistentListOf(first, second, third), selectedAccountId = secondId)
                open()
                val reopened = overlay().getChildAt(1) as ViewGroup
                val options = (0 until reopened.childCount).map(reopened::getChildAt)
                    .filterIsInstance<NativeDropdown<*>>().sortedBy { it.translationY }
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
            } finally {
                menu.close()
            }
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(previousPause)
            ShadowChoreographer.setFrameDelay(previousDelay)
        }
    }
}
