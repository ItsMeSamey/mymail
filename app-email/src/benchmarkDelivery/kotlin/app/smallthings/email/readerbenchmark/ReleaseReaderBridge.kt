package app.smallthings.email.readerbenchmark

import android.app.Instrumentation
import android.os.Bundle
import android.os.Looper
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.visual.DeliveryReaderFlags

/** The two SDK-only entry points of the separately installed release benchmark. */
object ReleaseReaderBridge {
    private val commonKeys = setOf("class", "visualFixture", "visualSourceRevision", "visualRouteNonce")

    private fun checkRequest(args: Bundle, selector: String, keys: Set<String>) {
        check(Looper.myLooper() != Looper.getMainLooper())
        check(args.keySet() == keys && args.getString("class") == "app.smallthings.email.visual.$selector")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        check(args.getString("visualRouteNonce")?.matches(Regex("[a-f0-9]{16}")) == true)
    }

    @JvmStatic
    fun measure(instrumentation: Instrumentation, args: Bundle) {
        checkRequest(args, "PerformanceRoutesTest#measureRealRoutes", commonKeys + setOf(
            "visualCapture", "visualDisplayIsolation", "visualDisplayWidthPx", "visualDisplayHeightPx",
            "visualDisplayDensityDpi", "visualFixtureScope", "visualReaderTiming",
        ))
        check(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-performance")
        check(args.getString("visualReaderTiming") == "touch-down-open")
        for ((key, bounds) in listOf(
            "visualDisplayWidthPx" to 320..2048, "visualDisplayHeightPx" to 320..2048,
            "visualDisplayDensityDpi" to 160..640,
        )) {
            check(args.getString(key)?.toIntOrNull()?.let { it in bounds } == true)
        }
        val mail = when (args.getString("visualFixture")) {
            "perf-reader-plain" -> PerfMail.PLAIN
            "perf-reader-html" -> PerfMail.HTML
            else -> error("Unexpected reader fixture")
        }
        ReaderBenchmarkRuntime.withSession(instrumentation, args) {
            val context = instrumentation.targetContext
            VisualFixtureAdapter.assertIsolatedPackage(context)
            DeliveryReaderFlags.verify(instrumentation)
            HomeOverviewVisualFixtures.seed(context, populateInbox = true).use { session ->
                mail.seed(session)
                IsolatedVisualDisplay.runIfRequested {
                    val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                    PerfWindowFrames(capture).use { frames ->
                        ReaderOpenTiming(capture).use { timing ->
                            val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
                            PerformanceReaderFixture.measure(home, session, mail, capture, frames, timing)
                        }
                    }
                }
            }
        }
    }

    @JvmStatic
    fun verifyAccountGuard(instrumentation: Instrumentation, args: Bundle) {
        checkRequest(args, "ReleaseReaderAccountGuardTest#secondSeedRejectsOccupiedPrivateFixture", commonKeys)
        check(args.getString("visualFixture") == "release-reader-account-guard")
        ReaderBenchmarkRuntime.withSession(instrumentation, args) {
            val context = instrumentation.targetContext
            VisualFixtureAdapter.assertEmptyFixture(context)
            HomeOverviewVisualFixtures.seed(context, populateInbox = false).use { owner ->
                owner.assertOwnedAccountsOnly()
                val failure = try {
                    HomeOverviewVisualFixtures.seed(context, populateInbox = false).close()
                    null
                } catch (rejected: IllegalStateException) {
                    rejected
                }
                check(failure?.message == "Visual seed requires an initially empty account store.")
                owner.assertOwnedAccountsOnly()
            }
            VisualFixtureAdapter.assertEmptyFixture(context)
        }
    }
}
