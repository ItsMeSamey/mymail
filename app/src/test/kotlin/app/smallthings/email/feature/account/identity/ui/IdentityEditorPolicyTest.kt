package app.smallthings.email.legacy.activity

import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Assert.assertEquals
import org.junit.Test

class IdentityEditorPolicyTest : RobolectricTest() {
    private val policy = IdentityEditorPolicy

    @Test
    fun bundleWinsWithoutChangingNewIdentityTitleAndExistingWritesRequireFreshness() {
        assertEquals(policy.TITLE_CREATE, policy.entry(create = true, restored = false))
        assertEquals(policy.ARGUMENT, policy.entry(create = false, restored = false))
        assertEquals(policy.TITLE_CREATE or policy.RESTORED, policy.entry(create = true, restored = true))
        assertEquals(policy.RESTORED, policy.entry(create = false, restored = true))

        assertEquals(policy.APPEND, policy.write(create = true, sameLatest = false))
        assertEquals(0, policy.write(create = false, sameLatest = false))
        assertEquals(policy.REPLACE, policy.write(create = false, sameLatest = true))
        assertEquals(0, policy.settle(accountGone = false, applied = false))
        assertEquals(policy.FINISH, policy.settle(accountGone = true, applied = false))
    }

    @Test
    fun textErrorsAreOnlyPublishedOnBlurAndNeverEnableSave() {
        assertEquals(0, policy.validation(false, true, false, false, false, true))
        assertEquals(policy.PRIMARY_REQUIRED, policy.validation(false, true, false, false, true, true))
        assertEquals(0, policy.validation(false, true, true, false, true, true))
        assertEquals(policy.REPLY_INVALID, policy.validation(true, false, false, false, true, false))
        assertEquals(0, policy.validation(true, false, false, true, true, false))
        assertEquals(policy.SAVE_ENABLED, policy.validation(true, true, false, false, true, false))
    }

    @Test
    fun unopenedSignatureUsesTheOriginalNullableValueEvenWithHtmlFormatSelected() {
        assertEquals(policy.KEEP_SIGNATURE, policy.signature(false, true, false))
        assertEquals(policy.SHOW_SIGNATURE or policy.SHOW_PREVIEW or policy.LOAD_SIGNATURE or policy.KEEP_SIGNATURE,
            policy.signature(true, true, false))
        assertEquals(policy.SHOW_SIGNATURE or policy.SHOW_PREVIEW, policy.signature(true, true, true))
        assertEquals(0, policy.signature(false, true, true))
    }
}
