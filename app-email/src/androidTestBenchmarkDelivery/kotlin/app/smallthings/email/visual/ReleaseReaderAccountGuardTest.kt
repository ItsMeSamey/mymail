package app.smallthings.email.visual

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseReaderAccountGuardTest {
    @Test
    fun secondSeedRejectsOccupiedPrivateFixture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        HomeOverviewVisualFixtures.seed(context, populateInbox = false).use { owner ->
            owner.assertOwnedAccountsOnly()
            val failure = assertThrows(IllegalStateException::class.java) {
                HomeOverviewVisualFixtures.seed(context, populateInbox = false).close()
            }
            assertEquals("Visual seed requires an initially empty account store.", failure.message)
            owner.assertOwnedAccountsOnly()
        }
        VisualFixtureAdapter.assertEmptyFixture(context)
    }
}
