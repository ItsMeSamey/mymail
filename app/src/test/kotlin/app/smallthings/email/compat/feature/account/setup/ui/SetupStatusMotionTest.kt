package app.smallthings.email.compat.feature.account.setup.ui

import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import app.smallthings.email.compat.feature.account.common.ui.AccountContentSize

class SetupStatusMotionTest {
    private val content = AccountStatusContentKey(false, null)
    private val loading = AccountStatusContentKey(true, null)

    @Test
    fun `source key ignores form and success changes but keeps actual error identity`() {
        val initial = AccountAutoDiscoveryContract.State()
        assertEquals(setupStatusContentKey(initial), setupStatusContentKey(initial.copy(
            configStep = AccountAutoDiscoveryContract.ConfigStep.PASSWORD, isSuccess = true,
        )))
        assertNotEquals(setupStatusContentKey(initial.copy(error = AccountAutoDiscoveryContract.Error.NetworkError)),
            setupStatusContentKey(initial.copy(error = AccountAutoDiscoveryContract.Error.UnknownError)))
        val folders = SpecialFoldersContract.State(isLoading = false,
            error = SpecialFoldersContract.Failure.LoadFoldersFailed("first"))
        assertNotEquals(setupStatusContentKey(folders), setupStatusContentKey(folders.copy(
            error = SpecialFoldersContract.Failure.LoadFoldersFailed("second"),
        )))
        assertEquals(setupStatusContentKey(folders), setupStatusContentKey(folders.copy(isSuccess = true)))
        assertNotEquals(setupStatusContentKey(CreateAccountContract.State()),
            setupStatusContentKey(CreateAccountContract.State(isLoading = false)))
    }

    @Test
    fun `same key updates never create a new actor or animate an ordinary resize`() {
        val motion = AccountStatusMotion()
        motion.target(content, animate = false)
        motion.measured(AccountContentSize(300, 200))
        val retained = motion.current
        assertFalse(motion.target(content.copy(), animate = true))
        motion.measured(AccountContentSize(300, 260))
        assertSame(retained, motion.current)
        assertEquals(AccountContentSize(300, 260), motion.size)
        assertFalse(motion.running)
    }

    @Test
    fun `enter keeps source delay and scale while previous content fades`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(89_000_000L, 1f)
        assertEquals(0f, motion.current!!.alpha.value, 0f)
        assertEquals(0.92f, motion.current!!.scale.value, 0f)
        motion.frame(200_000_000L, 1f)
        assertTrue(motion.current!!.alpha.value in 0.01f..0.99f)
        motion.frame(2_000_000_000L, 1f)
        assertEquals(1f, motion.current!!.alpha.value, 0f)
        assertEquals(1, motion.layers.size)
        assertEquals(AccountContentSize(300, 340), motion.size)
        assertFalse(motion.running)
    }

    @Test
    fun `reversal retains actor and sampled alpha instead of restarting invisible`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(35_000_000L, 1f)
        val original = motion.layers.first { it.key == content }
        val alpha = original.alpha.value
        motion.target(content, animate = true)
        assertSame(original, motion.current)
        assertEquals(alpha, motion.current!!.alpha.value, 0f)
        motion.frame(35_000_000L, 1f)
        assertEquals(alpha, motion.current!!.alpha.value, 0.0001f)
        motion.frame(51_000_000L, 1f)
        // Exit changes the same scale target1 to spring400; it must not keep enter delay90.
        assertTrue(motion.layers.first { it.key == loading }.scale.value > 0.92f)
    }

    @Test
    fun `duration scale changes integrate deltas once in both directions`() {
        val changing = transition()
        changing.frame(0L, 0.5f)
        changing.frame(50_000_000L, 0.5f) //100ms source time
        changing.frame(150_000_000L, 1f) //200ms source time
        val reference = transition()
        reference.frame(0L, 1f)
        reference.frame(200_000_000L, 1f)
        assertEquals(reference.current!!.alpha.value, changing.current!!.alpha.value, 0.0001f)
        assertEquals(reference.size, changing.size)
        changing.frame(175_000_000L, 0.5f) //250ms source time
        reference.frame(250_000_000L, 1f)
        assertEquals(reference.current!!.alpha.value, changing.current!!.alpha.value, 0.0001f)
    }

    @Test
    fun `paused time does not advance and zero scale finishes all actors and size`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(120_000_000L, 1f)
        val alpha = motion.current!!.alpha.value
        motion.pauseClock()
        motion.frame(20_000_000_000L, 1f)
        assertEquals(alpha, motion.current!!.alpha.value, 0f)
        motion.frame(20_001_000_000L, 0f)
        assertFalse(motion.running)
        assertEquals(1, motion.layers.size)
        assertEquals(1f, motion.current!!.alpha.value, 0f)
        assertEquals(AccountContentSize(300, 340), motion.size)
    }

    @Test
    fun `detachment settlement removes all outgoing actors without forgetting current key`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(120_000_000L, 1f)
        motion.finish()
        assertEquals(loading, motion.current!!.key)
        assertEquals(1, motion.layers.size)
        assertFalse(motion.running)
        assertFalse(motion.target(loading, animate = true))
    }

    private fun transition() = AccountStatusMotion().apply {
        target(content, animate = false)
        measured(AccountContentSize(300, 200))
        target(loading, animate = true)
        measured(AccountContentSize(300, 340))
    }
}
