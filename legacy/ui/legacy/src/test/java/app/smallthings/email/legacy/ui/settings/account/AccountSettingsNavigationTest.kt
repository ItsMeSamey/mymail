package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.preference.ListPreference
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.TestApp
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.notification.NotificationSettingsUpdater
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.test.R as TestR
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@Config(sdk = [28], qualifiers = "w360dp-h480dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AccountSettingsNavigationTest : LegacyMailRobolectricTest() {
    private val account = FakeLegacyAccount.create(name = "Original")
    private val accounts = FakeLegacyAccountManager(listOf(account))
    private lateinit var launch: Intent
    private var controller: ActivityController<AccountSettingsActivity>? = null
    private val activity get() = requireNotNull(controller).get()
    private val fragments get() = activity.supportFragmentManager
    private val menu get() = activity.findViewById<NativeMailToolbar>(R.id.toolbar).menu

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn TestR.style.Theme_ComposerDraftTest_Light } }
            viewModel { AccountSettingsViewModel(accounts, mock(), mock()) }
            single { AccountSettingsDataStoreFactory(accounts, mock(), DirectExecutorService(), mock(), mock(), mock(), TestApp.logger) }
            single<Vibrator> { mock() }
            single<NotificationSettingsUpdater> { mock() }
            single<AvatarDataMapper> { mock { on { toDomain(any()) } doReturn Avatar.Monogram(account.id, "VM") } }
            single<AccountAvatarEditor> { mock { on { attach(any(), any(), any(), any()) } doReturn {} } }
        })
        launch = Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", account.id.toString())
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch).setup().visible()
    }

    @After
    fun close() {
        controller?.pause()?.stop()?.destroy()
    }

    @Test
    fun popRestoresTheSameListPositionWithCurrentSummariesTitleAndMenu() {
        val root = section("main")
        val list = root.listView
        val adapter = requireNotNull(list.adapter)
        val layout = list.layoutManager as LinearLayoutManager
        val link = (adapter as PreferencePositionCallback).getPreferenceAdapterPosition("notifications")
        layout.scrollToPositionWithOffset(link, 0)
        await { list.findViewHolderForAdapterPosition(link) != null && !list.isLayoutRequested }
        val position = layout.findFirstVisibleItemPosition()
        val top = requireNotNull(layout.findViewByPosition(position)).top

        var titleAtChildStart: CharSequence? = null
        val callbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                if (f is AccountSettingsFragment && f.preferenceScreen.key == "notifications") {
                    titleAtChildStart = activity.title
                }
            }
        }
        fragments.registerFragmentLifecycleCallbacks(callbacks, false)
        activity.showSettingsScreen(root, "notifications")
        activity.showSettingsScreen(root, "folders")
        val child = section("notifications")
        fragments.unregisterFragmentLifecycleCallbacks(callbacks)
        assertEquals(child.preferenceScreen.title, titleAtChildStart)
        assertEquals(1, fragments.backStackEntryCount)
        assertTrue(root.isHidden)
        assertFalse(list.isShown)
        assertEquals(Lifecycle.State.STARTED, root.viewLifecycleOwner.lifecycle.currentState)
        assertSame(list, root.listView)
        activity.showSettingsScreen(root, "folders")
        fragments.executePendingTransactions()
        assertEquals(1, fragments.backStackEntryCount)
        assertEquals(child.preferenceScreen.title, activity.title)
        await { menu.findItem(R.id.delete_account) == null }
        accounts.updateSync(account.id) {
            it.copy(name = "Changed", profile = it.profile.copy(name = "Changed"), showPictures = ShowPictures.ALWAYS)
        }

        activity.onBackPressedDispatcher.onBackPressed()
        assertSame(root, section("main"))
        await { menu.findItem(R.id.delete_account)?.isVisible == true }
        assertSame(list, root.listView)
        assertSame(adapter, list.adapter)
        assertEquals(position, layout.findFirstVisibleItemPosition())
        assertEquals(top, requireNotNull(layout.findViewByPosition(position)).top)
        assertEquals(root.preferenceScreen.title, activity.title)
        assertEquals("Changed", root.findPreference<AccountNamePreference>("account_description")?.text)
        assertEquals(ShowPictures.ALWAYS.name, root.findPreference<ListPreference>("show_pictures_enum")?.value)
    }

    @Test
    fun restoringSavedActivityWithCoveredOverviewResumesOnlyTheChildUntilBack() {
        val first = section("main")
        activity.showSettingsScreen(first, "notifications")
        section("notifications")
        val state = Bundle()
        requireNotNull(controller).pause().stop().saveInstanceState(state).destroy()
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch)
        requireNotNull(controller).create(state).start().restoreInstanceState(state).postCreate(state)
            .resume().postResume().visible()

        val child = section("notifications")
        val root = fragments.fragments.filterIsInstance<AccountSettingsFragment>().single { it.preferenceScreen.key == "main" }
        assertNotSame(first, root)
        assertTrue(root.isHidden)
        assertEquals(Lifecycle.State.STARTED, root.viewLifecycleOwner.lifecycle.currentState)
        assertEquals(child.preferenceScreen.title, activity.title)
        assertEquals(1, fragments.backStackEntryCount)
        activity.onBackPressedDispatcher.onBackPressed()
        assertSame(root, section("main"))
        await { menu.findItem(R.id.delete_account)?.isVisible == true }
        assertEquals(root.preferenceScreen.title, activity.title)
        assertEquals(0, fragments.backStackEntryCount)
    }

    private fun section(key: String): AccountSettingsFragment {
        fun active() = fragments.fragments.filterIsInstance<AccountSettingsFragment>().singleOrNull {
            it.isResumed && it.isVisible && it.preferenceScreen.key == key && it.listView.childCount > 0
        }
        await { active() != null }
        return requireNotNull(active())
    }

    private fun await(ready: () -> Boolean) {
        repeat(120) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertTrue("Account settings state did not settle", ready())
    }
}
