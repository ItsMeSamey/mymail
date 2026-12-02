package app.smallthings.email.core.preference.network

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class RenderedMessageLimitTest {
    @Test fun explicitZeroSurvivesRoundTripThroughMap() {
        val key = StorageLimitKey.RENDERED_MESSAGES
        val defaults = StorageLimits()
        assertThat(defaults.value(key)).isEqualTo(512)
        val disabled = defaults.withValue(key, 0).withValue(StorageLimitKey.ATTACHMENTS, 64)
        assertThat(disabled.value(key)).isEqualTo(0)
        assertThat(disabled.withValue(key, 512).value(key)).isEqualTo(512)
        assertThat(defaults.value(StorageLimitKey.ATTACHMENTS)).isEqualTo(0)
    }
}
