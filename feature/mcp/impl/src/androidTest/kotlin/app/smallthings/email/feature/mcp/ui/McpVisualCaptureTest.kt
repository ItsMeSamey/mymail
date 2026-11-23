package app.smallthings.email.feature.mcp.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.feature.mcp.fixture.McpFixtureApplication
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in synthetic captures in the existing no-network library test APK; never the personal app. */
@RunWith(AndroidJUnit4::class)
class McpVisualCaptureTest {
    @Test fun captureNativeMcpWindow(): Unit = IsolatedVisualDisplay.runIfRequested {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "synthetic-mcp-ui")
        val fixtureId = checkNotNull(args.getString("visualFixture"))
        check(fixtureId in McpVisualFixture.IDS)
        val revision = checkNotNull(args.getString("visualSourceRevision")).trim()
        check(revision.isNotEmpty())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        check(instrumentation.targetContext.packageName == McpFixtureApplication.PACKAGE)
        check(instrumentation.context.packageName == McpFixtureApplication.PACKAGE)
        val app = instrumentation.targetContext.applicationContext as McpFixtureApplication
        val privacy = McpVisualPrivacy(app)
        var applicationAfterAttach: Configuration? = null
        var fixture: McpVisualFixture? = null
        var png: File? = null
        lateinit var capture: McpVisualWindowCapture
        capture = McpVisualWindowCapture(instrumentation) {
            privacy.assertUnchanged()
            fixture?.let { value -> capture.onMain { value.assertUnchanged() } }
        }
        // Resources configuration is mutable and updated on the main thread.
        val applicationConfiguration = capture.onMain { Configuration(app.resources.configuration) }
        val intent = Intent(instrumentation.context, McpApprovalTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ActivityScenario.launch<McpApprovalTestActivity>(intent, IsolatedVisualDisplay.optionsFor(intent)).use { scenario ->
                try {
                    scenario.onActivity { host ->
                        IsolatedVisualDisplay.checkActivity(host)
                        applicationAfterAttach = Configuration(app.resources.configuration)
                        fixture = McpVisualFixture.create(host, fixtureId)
                    }
                    val current = checkNotNull(fixture)
                    val readyBy = SystemClock.uptimeMillis() + 5_000
                    while (!capture.onMain { current.activityReady() }) {
                        check(SystemClock.uptimeMillis() < readyBy) { "Synthetic MCP renderer did not attach." }
                        SystemClock.sleep(20)
                    }
                    capture.onMain { current.preparePositionOrPreview() }
                    val ownedWindow = capture.onMain { current.window }
                    val windowReadyBy = SystemClock.uptimeMillis() + 5_000
                    while (!capture.onMain {
                        val decor = ownedWindow.decorView
                        decor.isAttachedToWindow && decor.isLaidOut && decor.hasWindowFocus() &&
                            decor.width > 0 && decor.height > 0
                    }) {
                        check(SystemClock.uptimeMillis() < windowReadyBy) { "Owned MCP window did not become ready." }
                        SystemClock.sleep(20)
                    }
                    capture.onMain {
                        assertApplicationConfigurationUnchanged(
                            applicationConfiguration,
                            Configuration(app.resources.configuration),
                            applicationAfterAttach,
                            "fixture",
                        )
                    }
                    val metadata = capture.onMain { current.metadata(revision) }
                    png = capture.capture(current.host, ownedWindow, fixtureId, current.renderer, metadata)
                    privacy.assertUnchanged()
                    capture.onMain { current.assertUnchanged() }
                } finally {
                    capture.onMain {
                        try { fixture?.close() } finally { fixture = null }
                    }
                }
            }
            privacy.assertUnchanged()
            capture.onMain {
                assertApplicationConfigurationUnchanged(
                    applicationConfiguration,
                    Configuration(app.resources.configuration),
                    applicationAfterAttach,
                    "closed",
                )
            }
        } catch (failure: Throwable) {
            png?.let { file ->
                File(file.parentFile, file.nameWithoutExtension + ".json").delete()
                file.delete()
            }
            throw failure
        }
    }
    private fun assertApplicationConfigurationUnchanged(
        expected: Configuration,
        actual: Configuration,
        afterAttach: Configuration?,
        phase: String,
    ) {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        check(actual == expected) {
            "Application configuration changed ($phase): " +
                configurationDifference(expected, actual) +
                "; afterAttach=" + (afterAttach?.let { configurationDifference(expected, it) } ?: "unavailable")
        }
    }

    /** Bounded qualifiers only: no Configuration.toString(), locale identifiers or carrier values. */
    private fun configurationDifference(before: Configuration, after: Configuration): String {
        val changed = buildList<String> {
            fun field(name: String, old: Number, new: Number) {
                if (old != new) add("$name=$old->$new")
            }
            field("fontScale", before.fontScale, after.fontScale)
            field("uiMode", before.uiMode, after.uiMode)
            field("densityDpi", before.densityDpi, after.densityDpi)
            field("screenWidthDp", before.screenWidthDp, after.screenWidthDp)
            field("screenHeightDp", before.screenHeightDp, after.screenHeightDp)
            field("smallestScreenWidthDp", before.smallestScreenWidthDp, after.smallestScreenWidthDp)
            field("orientation", before.orientation, after.orientation)
            field("screenLayout", before.screenLayout, after.screenLayout)
            field("colorMode", before.colorMode, after.colorMode)
            field("touchscreen", before.touchscreen, after.touchscreen)
            field("keyboard", before.keyboard, after.keyboard)
            field("keyboardHidden", before.keyboardHidden, after.keyboardHidden)
            field("hardKeyboardHidden", before.hardKeyboardHidden, after.hardKeyboardHidden)
            field("navigation", before.navigation, after.navigation)
            field("navigationHidden", before.navigationHidden, after.navigationHidden)
            if (before.locales != after.locales) add("localesChanged")
            if (before.mcc != after.mcc || before.mnc != after.mnc) add("carrierQualifiersChanged")
        }
        return "diff=0x" + before.diff(after).toUInt().toString(16) + ", fields=$changed"
    }

}
