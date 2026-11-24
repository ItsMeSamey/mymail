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
        if (fixtureId.startsWith("mcp-send-preview-bottom-")) {
            check(args.getString("visualDisplayIsolation") == "private-own-focus")
        }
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
        val applicationBeforeAttach = capture.onMain { Configuration(app.resources.configuration) }
        val intent = Intent(instrumentation.context, McpApprovalTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ActivityScenario.launch<McpApprovalTestActivity>(intent, IsolatedVisualDisplay.optionsFor(intent)).use { scenario ->
                try {
                    scenario.onActivity { host ->
                        IsolatedVisualDisplay.checkActivity(host)
                        val attached = Configuration(app.resources.configuration)
                        assertApplicationPreferencesUnchanged(applicationBeforeAttach, attached)
                        if (args.getString("visualDisplayIsolation") == "private-own-focus") {
                            check(checkNotNull(host.display).displayId > 0)
                            check(displayQualifiers(attached) == displayQualifiers(host.resources.configuration)) {
                                "Application display qualifiers must match the verified owned Activity."
                            }
                        } else {
                            check(attached == applicationBeforeAttach) {
                                "A non-isolated launch must retain the original Application configuration."
                            }
                        }
                        // Android may update process resources when attaching to a different display.
                        // Fixture invariance starts here, before any production renderer is created.
                        applicationAfterAttach = attached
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
                    if (current.showsPreviewBottom) {
                        capture.onMain { current.requestPreviewBottom() }
                        val bottomReadyBy = SystemClock.uptimeMillis() + 5_000
                        while (!capture.onMain { current.previewBottomReady() }) {
                            check(SystemClock.uptimeMillis() < bottomReadyBy) { "The owned review could not scroll to the operation footer." }
                            SystemClock.sleep(20)
                        }
                    }
                    capture.onMain {
                        assertApplicationConfigurationUnchanged(
                            checkNotNull(applicationAfterAttach),
                            Configuration(app.resources.configuration),
                            applicationBeforeAttach,
                            "fixture",
                        )
                    }
                    val metadata = capture.onMain {
                        current.metadata(revision)
                            .put("applicationConfigurationBaseline", "owned-activity-attached-before-fixture")
                            .put("applicationConfigurationBeforeAttachDifference",
                                configurationDifference(applicationBeforeAttach, checkNotNull(applicationAfterAttach)))
                    }
                    png = capture.capture(current.host, ownedWindow, fixtureId, current.renderer, metadata)
                    privacy.assertUnchanged()
                    capture.onMain {
                        current.assertUnchanged()
                        if (current.showsPreviewBottom) check(current.previewBottomReady())
                    }
                } finally {
                    capture.onMain {
                        try { fixture?.close() } finally {
                            fixture = null
                            applicationAfterAttach?.let { baseline ->
                                assertApplicationConfigurationUnchanged(
                                    baseline,
                                    Configuration(app.resources.configuration),
                                    applicationBeforeAttach,
                                    "fixture-closed",
                                )
                            }
                        }
                    }
                }
            }
            privacy.assertUnchanged()
            capture.onMain {
                // Activity teardown may change display qualifiers again; preferences must not leak.
                assertApplicationPreferencesUnchanged(
                    applicationBeforeAttach,
                    Configuration(app.resources.configuration),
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
        beforeAttach: Configuration,
        phase: String,
    ) {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        check(actual == expected) {
            "Application configuration changed ($phase): " +
                configurationDifference(expected, actual) +
                "; beforeAttachTransition=" + configurationDifference(beforeAttach, expected)
        }
    }

    private fun assertApplicationPreferencesUnchanged(before: Configuration, after: Configuration) {
        check(before.uiMode == after.uiMode && before.fontScale == after.fontScale &&
            before.locales == after.locales && before.mcc == after.mcc && before.mnc == after.mnc) {
            "Owned display attachment/teardown must not change Application theme, font or locale preferences: " +
                configurationDifference(before, after)
        }
    }

    private fun displayQualifiers(value: Configuration): List<Int> = listOf(
        value.densityDpi, value.screenWidthDp, value.screenHeightDp, value.smallestScreenWidthDp,
        value.orientation, value.screenLayout, value.colorMode, value.touchscreen,
    )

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
