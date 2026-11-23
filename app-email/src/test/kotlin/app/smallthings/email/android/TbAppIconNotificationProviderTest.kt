package app.smallthings.email.android

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import app.smallthings.email.android.provider.TbAppIconNotificationProvider

class TbAppIconNotificationProviderTest {
    @Test
    fun `provides correct Email notification icon`() {
        val provider = TbAppIconNotificationProvider()
        val icon = provider.pushNotificationIcon

        assertThat(icon)
            .isEqualTo(app.smallthings.email.compat.core.ui.legacy.theme2.email.R.drawable.ic_logo_email_white)
    }
}
