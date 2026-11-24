package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.core.view.isVisible
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.StatusIndicator
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Display-only states of the real key-transfer layout. No account, presenter, key or provider is created. */
@RunWith(AndroidJUnit4::class)
class TransferLayoutCaptureTest {
    @Test
    fun captureOfflineTransferStates() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "synthetic-key-transfer")
        check(args.getString("visualFixture") == "transfer-states")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        IsolatedVisualDisplay.runIfRequested {
            val intent = Intent().setComponent(ComponentName(context.packageName, "app.smallthings.email.visual.VisualFixtureActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val host = IsolatedVisualDisplay.startActivity(intent)
            val capture = WindowCapture(ins) { VisualFixtureAdapter.assertEmptyFixture(context) }
            capture.onMain {
                host.setContentView(R.layout.crypto_key_transfer)
                for (id in intArrayOf(R.id.transferAddress1, R.id.transferAddress2)) {
                    host.findViewById<NativeXmlTextView>(id).text = "offline@example.invalid"
                }
            }
            for (state in listOf("initial", "error", "complete")) {
                capture.onMain {
                    val first = state == "initial"
                    val done = state == "complete"
                    host.findViewById<View>(R.id.transferSendButton).isVisible = first
                    host.findViewById<View>(R.id.transferMsgInfo).isVisible = first
                    host.findViewById<View>(R.id.transferLayoutGenerating).isVisible = !first
                    host.findViewById<View>(R.id.transferLayoutSending).isVisible = !first
                    host.findViewById<View>(R.id.transferLayoutFinish).isVisible = done
                    host.findViewById<View>(R.id.transferErrorSend).isVisible = state == "error"
                    host.findViewById<View>(R.id.transferButtonShowCode).isVisible = done
                    if (!first) {
                        host.findViewById<StatusIndicator>(R.id.transferProgressGenerating).setDisplayedChild(StatusIndicator.Status.OK)
                        host.findViewById<StatusIndicator>(R.id.transferProgressSending).setDisplayedChild(
                            if (done) StatusIndicator.Status.OK else StatusIndicator.Status.ERROR,
                        )
                    }
                }
                val end = SystemClock.uptimeMillis() + 5000
                while (!capture.onMain { host.window.decorView.hasWindowFocus() && !host.window.decorView.isLayoutRequested }) {
                    check(SystemClock.uptimeMillis() < end)
                    SystemClock.sleep(32)
                }
                capture.captureActivity(host, "transfer-$state")
            }
        }
    }
}
