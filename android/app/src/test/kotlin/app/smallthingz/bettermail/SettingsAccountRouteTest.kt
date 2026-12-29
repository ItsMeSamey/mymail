package app.smallthingz.bettermail

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsAccountRouteTest {
    @Test fun accountRowsAndOpenSettingsFollowOnlyOneMatchingOwner() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val model = controller.get().model
            val update = model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            fun replace(vararg items: JSONObject) { update.invoke(model, items.toList()) }
            fun pending(host: String) = JSONObject().put("host", host).put("user", "fixture").put("pending", "test")
            val first = pending("one.invalid")
            val second = pending("two.invalid")
            replace(first, second)
            assertEquals(model.accounts.value[0], model.accounts.value[1])
            val captured = model.settingsOwnerAt(0)
            replace(second, pending("ONE.invalid"))
            assertTrue(model.selectSettingsAccount(captured))
            assertEquals(1, model.settingsIndex)
            replace(first, second)
            assertEquals(0, model.settingsIndex)
            assertEquals("one.invalid", model.settingsAccount()?.host)
            replace(second)
            assertNull(model.settingsAccount())
            assertFalse(model.selectSettingsAccount(captured))
            replace(second, first)
            assertNull(model.settingsAccount())
            assertTrue(model.selectSettingsAccount(captured))
            replace(first, pending("ONE.invalid"))
            assertNull(model.settingsAccount())
            assertFalse(model.selectSettingsAccount(captured))
        } finally { controller.pause().stop().destroy() }
    }
}
