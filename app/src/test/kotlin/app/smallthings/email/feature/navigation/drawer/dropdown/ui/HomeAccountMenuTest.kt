package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.PopupMenu
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import kotlinx.collections.immutable.persistentListOf
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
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

    @Test fun accountChoicesDispatchDistinctIdentitiesAndSetup() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
            androidx.appcompat.R.style.Theme_AppCompat)
        val anchor = View(context)
        val menu = PopupMenu(context, anchor).menu
        val events = mutableListOf<DrawerContract.Event>()
        var state = DrawerContract.State()
        val chooser = HomeAccountMenu(anchor, { state }) { events.add(it) }
        val unified = UnifiedDisplayAccount(0, 0, false)
        val first = MailDisplayAccount(AccountIdFactory.create(), "Work", "first@example.invalid",
            0, hasAutoExpandFolder = false, unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
        val second = first.copy(id = AccountIdFactory.create(), email = "second@example.invalid")
        state = DrawerContract.State(accounts = persistentListOf(unified, first, second), selectedAccountId = second.id)
        chooser.populate(menu, state)
        assertThat(chooser.sameAccountChoices(state, state.copy(accounts = persistentListOf(
            unified.copy(unreadMessageCount = 1), first.copy(starredMessageCount = 2), second)))).isTrue()
        assertThat((0 until menu.size()).map { menu.getItem(it).title.toString() }).isEqualTo(listOf(
            context.getString(R.string.integrated_inbox_title), "Work (first@example.invalid)",
            "Work (second@example.invalid)", context.getString(R.string.add_account_action)))
        assertThat(menu.getItem(2).isChecked).isTrue()
        for (i in 0 until menu.size()) assertThat(menu.performIdentifierAction(menu.getItem(i).itemId, 0)).isTrue()
        assertThat(events.toList()).isEqualTo(listOf(DrawerContract.Event.OnAccountClick(unified),
            DrawerContract.Event.OnAccountClick(first), DrawerContract.Event.OnAccountClick(second),
            DrawerContract.Event.OnAddAccountClick))
        state = state.copy(accounts = persistentListOf(unified, second))
        events.clear()
        menu.performIdentifierAction(menu.getItem(1).itemId, 0)
        assertThat(events.isEmpty()).isTrue()

        menu.clear()
        chooser.populate(menu, state)
        assertThat(menu.size()).isEqualTo(3)
        assertThat(menu.getItem(0).title.toString()).isEqualTo(context.getString(R.string.integrated_inbox_title))
        assertThat(menu.getItem(1).title.toString()).isEqualTo(second.name)
        assertThat(menu.getItem(2).title.toString()).isEqualTo(context.getString(R.string.add_account_action))

        menu.clear()
        state = DrawerContract.State()
        chooser.populate(menu, state)
        assertThat(menu.size()).isEqualTo(1)
        assertThat(menu.getItem(0).icon).isNotNull()
        assertThat(menu.performIdentifierAction(menu.getItem(0).itemId, 0)).isTrue()
        assertThat(events.toList()).isEqualTo(listOf(DrawerContract.Event.OnAddAccountClick))
    }
}
