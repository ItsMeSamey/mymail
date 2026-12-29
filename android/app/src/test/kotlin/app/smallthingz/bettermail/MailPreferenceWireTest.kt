package app.smallthingz.bettermail

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MailPreferenceWireTest {
    @Test fun settingsUseUtf8BytesAcrossBothClients() {
        for (value in listOf("123", "true", "家庭 📫", "Ångström", "a".repeat(32768))) {
            val data = preferenceBytes(value)
            assertEquals(value.toByteArray().size, data.length())
            assertEquals(value, preferenceText(JSONArray(data.toString())))
        }
        assertEquals("[195,133]", preferenceBytes("Å").toString())
        assertTrue(runCatching { preferenceBytes("Å".repeat(16385)) }.isFailure)
        for (bytes in listOf("[]", "[256]", "[-1]", "[195]", "[null]", "[1.5]", "[\"97\"]"))
            assertEquals(bytes, "", preferenceText(JSONArray(bytes)))
    }
}
