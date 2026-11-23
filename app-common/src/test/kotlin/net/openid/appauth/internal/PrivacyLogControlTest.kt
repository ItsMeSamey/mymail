package net.openid.appauth.internal

import android.util.Log
import app.smallthings.email.core.android.testing.RobolectricTest
import java.io.PrintStream
import java.io.PrintWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.robolectric.shadows.ShadowLog

class PrivacyLogControlTest : RobolectricTest() {
    @Before
    fun enableAndroidLogging() {
        ShadowLog.reset()
        ShadowLog.setLoggable("AppAuth", Log.VERBOSE)
        Logger.setInstance(null)

        // Establish that the real AppAuth Android logging path is active first.
        Logger.error("positive control")
        assertEquals(1, ShadowLog.getLogsForTag("AppAuth").size)
    }

    @After
    fun resetLogger() {
        Logger.setInstance(null)
        ShadowLog.reset()
    }

    @Test
    fun callbackAndTokenErrorPayloadsCannotReachAndroidLogs() {
        PrivacyLogControl.install()

        // Exact AppAuth 0.11.1 callback and token-task logging signatures.
        Logger.warn(
            "State returned in authorization response (%s) does not match state from request (%s) - discarding response",
            "synthetic-returned-state",
            "synthetic-request-state",
        )
        Logger.debugWithStack(
            java.io.IOException("synthetic token endpoint with private-account@example.invalid"),
            "Failed to complete exchange request",
        )
        Logger.debugWithStack(
            org.json.JSONException("synthetic malformed access_token=private-token"),
            "Failed to complete exchange request",
        )
        Logger.errorWithStack(
            IllegalStateException("synthetic access_token=private-token"),
            "Token response error: %s",
            "synthetic-refresh-token",
        )

        assertEquals(1, ShadowLog.getLogsForTag("AppAuth").size)
        assertEquals("positive control", ShadowLog.getLogsForTag("AppAuth").single().msg)
    }

    @Test
    fun suppressionPreventsPayloadFormattingAndThrowableRendering() {
        PrivacyLogControl.install()
        val payload = object {
            override fun toString(): String = error("Payload must not be formatted")
        }
        val throwable = object : RuntimeException() {
            override fun printStackTrace(stream: PrintStream) = error("Throwable must not be rendered")
            override fun printStackTrace(writer: PrintWriter) = error("Throwable must not be rendered")
        }

        Logger.verbose("%s", payload)
        Logger.debug("%s", payload)
        Logger.info("%s", payload)
        Logger.warnWithStack(throwable, "%s", payload)
        Logger.errorWithStack(throwable, "%s", payload)

        assertEquals(1, ShadowLog.getLogsForTag("AppAuth").size)
    }
}
