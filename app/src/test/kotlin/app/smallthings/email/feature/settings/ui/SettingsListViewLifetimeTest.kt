package app.smallthings.email.legacy.ui.settings

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import androidx.core.view.descendants
import smallthingz.ui.components.NativeDropdown
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.NavHostFragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.ui.settings.export.SettingsExportFragment
import app.smallthings.email.legacy.ui.settings.export.SettingsExportViewModel
import org.smallthingz.ui.SettingsActionRow
import app.smallthings.email.legacy.ui.settings.SettingsHome.Action
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@Config(sdk = [28], qualifiers = "w224dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsListViewLifetimeTest : LegacyUiRobolectricTest() {
    @Test
    fun openingExportRetiresHomeRowsAndBackCreatesWorkingControls() = checkHomeRoundTrip(R.style.Theme_Email_Light)

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w320dp-h640dp-night")
    fun darkHomeSupportsLargeSystemLanguageAndAccountActions() {
        val resources = RuntimeEnvironment.getApplication().resources
        val previous = resources.configuration.fontScale
        try {
            RuntimeEnvironment.setFontScale(2f)
            checkHomeRoundTrip(R.style.Theme_Email_Dark)
        } finally {
            RuntimeEnvironment.setFontScale(previous)
        }
    }

    private fun checkHomeRoundTrip(theme: Int) {
        val work = UiFakeLegacyAccount.create(name = "Work").copy(isFinishedSetup = true)
        val personal = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), name = "Personal").copy(accountNumber = 1, isFinishedSetup = true)
        val accounts = FakeLegacyAccountManager(listOf(work, personal))
        loadKoinModules(module {
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn theme } }
            viewModel { SettingsViewModel(accounts) { it.run() } }
            viewModel { SettingsExportViewModel(accounts, mock(), get(), Dispatchers.Main.immediate) }
        })

        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            Robolectric.buildActivity(SettingsActivity::class.java).use { controller ->
                ShadowChoreographer.setPaused(false)
                try {
                    controller.setup().visible().windowFocusChanged(true)
                } finally {
                    ShadowChoreographer.setPaused(true)
                }
                val activity = controller.get()
                val decor = activity.window.decorView as ViewGroup
                await { decor.isAttachedToWindow }
                controller.windowFocusChanged(true)
                val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                val destinations = host.childFragmentManager
                val home = destinations.primaryNavigationFragment as SettingsListFragment
                val oldList = home.requireView() as RecyclerView
                val oldAdapter = oldList.adapter as SettingsHomeAdapter
                assertThat((0 until oldAdapter.itemCount).count { oldAdapter.row(it).action == Action.ConnectedApps }).isEqualTo(1)
                if (theme == R.style.Theme_Email_Dark) {
                    assertThat(activity.resources.configuration.fontScale).isEqualTo(2f)
                    assertThat(activity.resources.configuration.locales[0].language).isEqualTo("ar")
                }
                assertThat(oldAdapter.toolbarAction).isEqualTo(Action.Search)
                val workPosition = oldAdapter.accountPositions().first()
                val oldWorkRow = oldAdapter.row(workPosition)
                assertThat(oldAdapter.accounts[oldWorkRow.account].id).isEqualTo(work.id)
                val helper = (0 until oldList.itemDecorationCount).map(oldList::getItemDecorationAt)
                    .filterIsInstance<ItemTouchHelper>().single()
                val export = (0 until oldAdapter.itemCount).single { position ->
                    oldAdapter.row(position).action == Action.Export
                }
                oldList.scrollToPosition(export)
                await { oldList.findViewHolderForAdapterPosition(export)?.itemView?.isShown == true }
                val exportView = oldList.findViewHolderForAdapterPosition(export)!!.itemView as ViewGroup
                assertThat(exportView.descendants.filterIsInstance<SettingsActionRow>().single().performClick()).isTrue()
                await { destinations.primaryNavigationFragment is SettingsExportFragment && home.view == null }

                assertThat(oldList.adapter).isNull()
                assertThat((0 until oldList.itemDecorationCount).any { oldList.getItemDecorationAt(it) === helper }).isFalse()
                assertThat(oldAdapter.commitMove(oldWorkRow, workPosition, 1)).isFalse()
                activity.onBackPressedDispatcher.onBackPressed()
                await { destinations.primaryNavigationFragment === home && home.view != null }

                val list = home.requireView() as RecyclerView
                val adapter = list.adapter as SettingsHomeAdapter
                assertThat(list).isNotSameInstanceAs(oldList)
                assertThat(adapter).isNotSameInstanceAs(oldAdapter)
                assertThat(oldAdapter.commitMove(oldWorkRow, workPosition, 1)).isFalse()
                assertThat(adapter.accountPositions().map { adapter.accounts[adapter.row(it).account].id }).isEqualTo(listOf(work.id, personal.id))
                val firstPosition = adapter.accountPositions().first()
                list.scrollToPosition(firstPosition)
                await { list.findViewHolderForAdapterPosition(firstPosition)?.itemView?.isShown == true }
                val accountView = list.findViewHolderForAdapterPosition(firstPosition)!!.itemView as ViewGroup
                val control = accountView.descendants.filterIsInstance<SettingsActionRow>().single()
                assertThat(control.contentDescription.toString()).isEqualTo("${work.name}, ${work.email}")
                assertThat(control.requestFocusFromTouch() && control.isFocused).isTrue()
                val down = control.createAccessibilityNodeInfo().actionList.single {
                    it.label == activity.getString(R.string.reverb_settings_move_account_down)
                }
                assertThat(control.performAccessibilityAction(down.id, null)).isTrue()
                await { adapter.accountPositions().map { adapter.accounts[adapter.row(it).account].id } == listOf(personal.id, work.id) }

                list.scrollToPosition(0)
                fun themeField() = list.findViewById<ViewGroup>(R.id.application_theme_selector)
                    ?.descendants?.filterIsInstance<NativeDropdown<*>>()?.firstOrNull { it.isShown }
                // Back restores the fragment before its entry animation and RecyclerView updates finish.
                // The chooser retires a session whose anchor moves after activation.
                await("restored theme field is ready for input") {
                    val field = themeField() ?: return@await false
                    val bounds = Rect()
                    home.viewLifecycleOwner.lifecycle.currentState == Lifecycle.State.RESUMED &&
                        decor.hasWindowFocus() && !list.isLayoutRequested && !list.hasPendingAdapterUpdates() &&
                        list.itemAnimator?.isRunning != true && list.translationX == 0f && list.alpha == 1f &&
                        !field.isLayoutRequested && field.getGlobalVisibleRect(bounds) &&
                        bounds.width() == field.width && bounds.height() == field.height
                }
                assertThat(checkNotNull(themeField()).performClick()).isTrue()
                await("fresh theme chooser is open") {
                    decor.descendants.any {
                        it.isShown && it.createAccessibilityNodeInfo()?.className == "android.widget.NumberPicker"
                    }
                }
                activity.onBackPressedDispatcher.onBackPressed()
                assertThat(destinations.primaryNavigationFragment).isSameInstanceAs(home)
                assertThat(activity.isFinishing).isFalse()
            }
        } finally {
            ShadowChoreographer.setPaused(paused)
            ShadowChoreographer.setFrameDelay(delay)
        }
    }

    @Test
    fun replacingTheAccountRowsDuringADragDiscardsTheDrop() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.Theme_Email_Light)
        val recycler = RecyclerView(context).apply { layoutManager = LinearLayoutManager(context) }
        val first = SettingsAccount(AccountIdFactory.create(), "Work", "work@example.com")
        val second = SettingsAccount(AccountIdFactory.create(), "Personal", "personal@example.com")
        val moves = mutableListOf<Pair<AccountId, Int>>()
        val list = SettingsHomeAdapter(recycler, mock(), mock(), listOf(first, second), { _, _ -> }, { false }) {
            id, position, _ -> moves += id to position
        }
        recycler.adapter = list
        val from = list.accountPositions().first()
        val to = from + 1
        var row = list.row(from)
        list.publish(listOf(first, second))
        assertThat(list.moveRow(row, from, to)).isFalse()
        assertThat(list.commitMove(row, to, 0)).isFalse()

        row = list.row(from)
        assertThat(list.moveRow(row, from, to)).isTrue()
        list.publish(listOf(first, second))
        assertThat(list.commitMove(row, to, 0)).isFalse()
        assertThat(moves.isEmpty()).isTrue()

        row = list.row(from)
        assertThat(list.moveRow(row, from, to)).isTrue()
        assertThat(list.commitMove(row, to, 0)).isTrue()
        assertThat(moves).isEqualTo(listOf(first.id to 1))
    }

    private fun SettingsHomeAdapter.accountPositions() =
        (0 until itemCount).filter { row(it).action == Action.Account }

    private fun await(reason: String = "expected UI state", condition: () -> Boolean) {
        repeat(80) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertThat(condition(), name = reason).isTrue()
    }
}
