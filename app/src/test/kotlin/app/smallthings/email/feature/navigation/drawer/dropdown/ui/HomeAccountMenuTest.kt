package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import smallthingz.ui.components.NativeDecorativeIconView
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import kotlinx.collections.immutable.persistentListOf
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isSameAs
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HomeAccountMenuTest {
    @Test fun unnamedManageFoldersTargetUsesEmailAlongsideNamedAccount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unnamed = MailDisplayAccount(AccountIdFactory.create(), "  ", "personal@example.invalid",
            0, hasAutoExpandFolder = false, unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
        val work = unnamed.copy(id = AccountIdFactory.create(), name = "Work", email = "work@example.invalid")
        val unified = UnifiedDisplayAccount(0, 0, false)
        val state = DrawerContract.State(accounts = persistentListOf(unified, unnamed, work), selectedAccountId = unified.id)
        val targets = state.manageableAccounts()
        assertThat(targets.map { context.accountLabel(it, targets) }).isEqualTo(listOf(unnamed.email, work.name))
    }

    @Test fun accountChoicesDispatchDistinctCurrentIdentities() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
            androidx.appcompat.R.style.Theme_AppCompat)
        val events = mutableListOf<DrawerContract.Event>()
        var state = DrawerContract.State()
        val chooser = HomeAccountMenu(View(context), { state }) { events.add(it) }
        val unified = UnifiedDisplayAccount(0, 0, false)
        val first = MailDisplayAccount(AccountIdFactory.create(), "Work", "first@example.invalid",
            0, hasAutoExpandFolder = false, unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
        val second = first.copy(id = AccountIdFactory.create(), email = "second@example.invalid")
        state = DrawerContract.State(accounts = persistentListOf(unified, first, second), selectedAccountId = second.id)
        assertThat(chooser.sameAccountChoices(state, state.copy(accounts = persistentListOf(
            unified.copy(unreadMessageCount = 1), first.copy(starredMessageCount = 2), second)))).isTrue()
        assertThat(context.selectedAccountLabel(state)).isEqualTo("Work (second@example.invalid)")
        state.accounts.forEach { chooser.selectAccount(it.id) }
        assertThat(events.toList()).isEqualTo(listOf(DrawerContract.Event.OnAccountClick(unified),
            DrawerContract.Event.OnAccountClick(first), DrawerContract.Event.OnAccountClick(second)))
        state = state.copy(accounts = persistentListOf(unified, second))
        events.clear()
        chooser.selectAccount(first.id)
        chooser.selectAccount(null)
        assertThat(events.isEmpty()).isTrue()
        assertThat(context.selectedAccountLabel(state)).isEqualTo(second.name)
        assertThat(context.selectedAccountLabel(state.copy(selectedAccountId = unified.id)))
            .isEqualTo(context.getString(R.string.integrated_inbox_title))
    }

    @Test fun avatarAndCountChangesRebindTheSameDecorationsWithFullAccessibleCounts() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
            R.style.Theme_Email_Light)
        val id = AccountIdFactory.create()
        val account = MailDisplayAccount(id, "Work", "work@example.invalid", 0xff1565c0.toInt(),
            Avatar.Icon(id, "group"), hasAutoExpandFolder = false, unreadMessageCount = 101, starredMessageCount = 2,
            hasError = false)
        val before = context.accountOptionContent(account, null)
        assertThat(before.leading is NativeAvatarView).isTrue()
        assertThat(before.trailing).isNotNull()
        assertThat(before.stateDescription).isEqualTo("101 unread, 2 starred")

        val updated = account.copy(avatar = Avatar.Monogram(id, "W"), color = 0xff512da8.toInt(), unreadMessageCount = 1001)
        val after = context.accountOptionContent(updated, before)
        assertThat(after.leading).isSameAs(before.leading)
        assertThat(after.trailing).isSameAs(before.trailing)
        assertThat(after.stateDescription).isEqualTo("1001 unread, 2 starred")
        assertThat(context.accountOptionContent(updated.copy(unreadMessageCount = 0, starredMessageCount = 0), after).trailing)
            .isNull()

        val unified = context.accountOptionContent(UnifiedDisplayAccount(4, 3, false), null)
        assertThat(unified.leading is NativeDecorativeIconView).isTrue()
        assertThat(unified.stateDescription).isEqualTo("4 unread, 3 starred")
    }
}
