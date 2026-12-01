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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HomeAccountMenuTest {
    @Test fun accountChoicesDispatchDistinctIdentitiesAndSetup() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
            androidx.appcompat.R.style.Theme_AppCompat)
        val anchor = View(context)
        val menu = PopupMenu(context, anchor).menu
        val events = mutableListOf<DrawerContract.Event>()
        val chooser = HomeAccountMenu(anchor) { events.add(it) }
        val unified = UnifiedDisplayAccount(0, 0, false)
        val first = MailDisplayAccount(AccountIdFactory.create(), "Work", "first@example.invalid",
            0, hasAutoExpandFolder = false, unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
        val second = first.copy(id = AccountIdFactory.create(), email = "second@example.invalid")
        chooser.populate(menu, DrawerContract.State(accounts = persistentListOf(unified, first, second),
            selectedAccountId = second.id))
        assertEquals(listOf(context.getString(R.string.integrated_inbox_title),
            "Work (first@example.invalid)", "Work (second@example.invalid)", context.getString(R.string.add_account_action)),
            (0 until menu.size()).map { menu.getItem(it).title.toString() })
        assertTrue(menu.getItem(2).isChecked)
        for (i in 0 until menu.size()) assertTrue(menu.performIdentifierAction(menu.getItem(i).itemId, 0))
        assertEquals(listOf(DrawerContract.Event.OnAccountClick(unified), DrawerContract.Event.OnAccountClick(first),
            DrawerContract.Event.OnAccountClick(second), DrawerContract.Event.OnAddAccountClick), events)
    }
}
