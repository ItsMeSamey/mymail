package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

class BackupRoleReplayTest {
    @Test fun exactShapeCanReplayWithoutRetainingKeysValuesOrHooks() {
        Log.logger = TestLogger()
        val last = Settings.Replay()
        val left = mapOf("left" to versions(1 to Settings.StringSetting("left-default")))
        val right = mapOf("right" to versions(1 to Settings.StringSetting("right-default")))
        val first = Settings.plan(left, 1, 0, null, last)
        assertSame(first, Settings.plan(right, 1, 0, null, last))
        assertEquals("right-default", Settings.validate(1, right, emptyMap(), true, last)["right"])
        assertEquals("new", Settings.validate(1, left, mapOf("left" to "new"), true, last)["left"])
        assertFalse(first === Settings.plan(left, 1, 0, emptySet(), last))
        assertEquals(0, Settings.plan(left, 1, 1, emptySet(), last).size)
        assertEquals(1, Settings.plan(left, 1, 2, setOf(2), last).size)
        assertEquals(0, Settings.plan(left, 1, 2, emptySet(), last).size)
        assertEquals(1, Settings.plan(left, 0, 2, emptySet(), last).size)
        left.getValue("left")[2] = null
        assertEquals(2, Settings.plan(left, 0, 2, emptySet(), last).size)
        assertEquals(1, Settings.plan(left, 0, 1, emptySet(), last).size)
    }
}
