package app.smallthings.email.legacy

import android.app.Application
import org.junit.runner.RunWith
import org.koin.test.AutoCloseKoinTest
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Robolectric test that creates an instance of our [Application] test class [LegacyUiTestApp].
 *
 * See also [RobolectricTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = LegacyUiTestApp::class)
abstract class LegacyUiRobolectricTest : AutoCloseKoinTest()
