package app.smallthings.email.visual

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import java.util.IdentityHashMap

/** One synthetic A → Back → C sequence. A's untouched next page is B. All observations are on main. */
internal class BackDifferentTiming : View.OnAttachStateChangeListener, AutoCloseable {
    private val servedAt = IdentityHashMap<WebView, Long>()
    private var predicted: MessageWebView? = null
    private var resetHost: ViewGroup? = null
    private var evidence = "none"
    private var seenSubmitted = 0L
    private var resetAttached = 0L
    private var resetDetached = 0L
    private var resetCommitted = 0L
    private var awaitingCommit = false
    private var scrubbingAtDown = false
    private var bindStart = 0L
    private var bindEnd = 0L
    private val acquisitions = mutableListOf<Pair<String, Long>>()
    var back = 0L
    var down = 0L
        private set

    fun observe(name: String, web: WebView?, nanos: Long) {
        if (name == "qa-passive-main-frame-served-inline" && web != null && back == 0L) {
            val page = generateSequence(web.parent as? View) { it.parent as? View }.firstOrNull { it.id == R.id.message_view }
            if ((web.parent as? View)?.id == R.id.reader_body_slot &&
                page?.findViewById<TextView>(R.id.subject)?.text?.toString() == PerfMail.BACK_B.subject &&
                !servedAt.containsKey(web)) servedAt[web] = nanos
        }
        if (name == "spare-reset-committed" && awaitingCommit && predicted?.parent == null &&
            predicted?.webViewClient?.javaClass == WebViewClient::class.java) {
            // The pool removes this exact view and installs the neutral client immediately before this mark.
            resetCommitted = nanos
            awaitingCommit = false
        }
        if (down != 0L && name in acquisitionNames) {
            acquisitions += name to nanos
        }
    }

    fun selectedPhase(name: String, nanos: Long) {
        if (down == 0L) return
        when (name) {
            "body-container-inflate-start" -> { check(bindStart == 0L); bindStart = nanos }
            "body-container-inflate-complete" -> { check(bindEnd == 0L); bindEnd = nanos }
        }
    }

    fun watchBeforeBack(home: MessageHomeActivity, selected: WebView) {
        val pager = checkNotNull(home.findViewById<ViewGroup>(R.id.message_viewpager))
        val pages = checkNotNull(pager.getChildAt(0) as? RecyclerView)
        check(pages.scrollState == RecyclerView.SCROLL_STATE_IDLE)
        val first = checkNotNull(pages.findViewHolderForAdapterPosition(0)).itemView
        check(pages.findChildViewUnder(pages.width / 2f, pages.height / 2f) === first)
        check(first.findViewById<TextView>(R.id.subject)?.text?.toString() == PerfMail.BACK_A.subject)
        check(first.findViewById<WebView>(R.id.message_content) === selected && selected.isShown &&
            selected.rootView === home.window.decorView)
        if (pages.adapter?.itemCount != 3) return
        val item = pages.findViewHolderForAdapterPosition(1)?.itemView ?: return
        if (item.findViewById<TextView>(R.id.subject)?.text?.toString() != PerfMail.BACK_B.subject) return
        val slot = item.findViewById<ViewGroup>(R.id.reader_body_slot) ?: return
        val web = (0 until slot.childCount).map(slot::getChildAt).filterIsInstance<MessageWebView>().singleOrNull() ?: return
        check(web !== selected && web.visibility == View.INVISIBLE && web.settings.blockNetworkLoads)
        // Either witness proves submission on this exact adjacent renderer. Neither waits for readiness.
        seenSubmitted = servedAt[web] ?: if (web.committedReaderDocumentUrl != null) System.nanoTime() else 0L
        evidence = when {
            servedAt.containsKey(web) -> "owned-B-inline-main-frame-served"
            seenSubmitted != 0L -> "owned-B-commit-present-at-back"
            else -> "owned-B-mounted-submission-unconfirmed"
        }
        predicted = web
        resetHost = checkNotNull(home.findViewById<ViewGroup>(R.id.reader_reset_host))
        web.addOnAttachStateChangeListener(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (v === predicted && back != 0L && resetAttached == 0L && v.parent === resetHost &&
            v.id == View.NO_ID && v.visibility == View.INVISIBLE && v.layoutParams.width == 1 && v.layoutParams.height == 1) {
            resetAttached = System.nanoTime()
        }
    }

    override fun onViewDetachedFromWindow(v: View) {
        if (v !== predicted || resetAttached == 0L || resetDetached != 0L) return
        resetDetached = System.nanoTime()
        awaitingCommit = true
        // A timeout or destruction can also detach a view. Do not attribute a later turn's anonymous commit.
        Handler(Looper.getMainLooper()).post { awaitingCommit = false }
    }

    fun onDown(window: View, nanos: Long) {
        check(back > 0L && down == 0L)
        down = nanos
        scrubbingAtDown = resetHost?.rootView === window && predicted?.parent === resetHost &&
            resetAttached != 0L && resetDetached == 0L
    }

    fun result(up: Long, verified: Long, selected: WebView): JSONObject {
        check(0L < back && back <= down && down < up && up <= bindStart && bindStart <= bindEnd && bindEnd <= verified)
        val classification = when {
            seenSubmitted == 0L -> "unexercised-no-confirmed-B-submission"
            resetCommitted in 1..down -> "unexercised-B-reset-before-C-down"
            scrubbingAtDown && resetCommitted >= down -> "confirmed-B-reset-overlapped-C-down"
            scrubbingAtDown -> "unqualified-B-scrub-at-down-without-matching-commit"
            else -> "unexercised-no-owned-B-reset-at-C-down"
        }
        fun ms(nanos: Long): Any = if (nanos == 0L) JSONObject.NULL else (nanos - down) / 1_000_000.0
        val inBind = acquisitions.filter { it.second in bindStart..bindEnd }.map { it.first }
        return JSONObject().put("cohort", COHORT).put("classification", classification).put("BSubmissionEvidence", evidence)
            .put("BSubmissionObservedMsFromDown", ms(seenSubmitted)).put("backMsFromDown", ms(back))
            .put("BResetAttachMsFromDown", ms(resetAttached)).put("BResetDetachMsFromDown", ms(resetDetached))
            .put("BResetCommitMsFromDown", ms(resetCommitted)).put("CDownMs", 0)
            .put("CUpMs", ms(up)).put("CBindStartMs", ms(bindStart)).put("CBindEndMs", ms(bindEnd))
            .put("CVerifiedDrawableMs", ms(verified)).put("CUsedObservedBRenderer", predicted?.let { it === selected } ?: JSONObject.NULL)
            .put("newRendererStartsInBind", inBind.count { it == "renderer-new-start" })
            .put("newRendererCompletionsInBind", inBind.count { it == "renderer-new-ready" })
            .put("readySpareAcquisitionsInBind", inBind.count { it == "renderer-acquired-spare" })
    }

    override fun close() {
        predicted?.removeOnAttachStateChangeListener(this)
        predicted = null
        resetHost = null
        servedAt.clear()
    }

    companion object {
        private val acquisitionNames = setOf("renderer-new-start", "renderer-new-ready", "renderer-acquired-spare")
        const val COHORT = "back-different-touch"
        fun seed(session: HomeOverviewVisualFixtures.Session) {
            session.assertOwnedAccountsOnly()
            val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            check(folder.getMessageServerIds().isEmpty())
            runBlocking {
                for ((i, mail) in PerfMail.backRows.withIndex()) {
                    val raw = listOf("From: sender@example.invalid", "To: owned@example.invalid", "Subject: " + mail.subject,
                        "Date: Tue, 1 Jan 2030 " + (12 - i) + ":00:00 +0000", "Message-ID: <" + mail.uid + "@example.invalid>",
                        "MIME-Version: 1.0", "Content-Type: text/plain; charset=utf-8", "", mail.text).joinToString("\r\n")
                    val msg = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { uid = mail.uid }
                    folder.saveMessage(msg, MessageDownloadState.FULL)
                }
            }
            check(folder.getMessageServerIds().toSet() == PerfMail.backRows.map { it.uid }.toSet())
            verifyFlags(session, opened = false)
        }

        fun verifyFlags(session: HomeOverviewVisualFixtures.Session, opened: Boolean = true) {
            session.assertOwnedAccountsOnly()
            val folder = GlobalContext.get().get<LocalStoreProvider>().getInstance(session.accountId).getFolder("inbox")
            for (mail in PerfMail.backRows) {
                check(checkNotNull(folder.getMessage(mail.uid)).isSet(Flag.SEEN) == (opened && mail != PerfMail.BACK_B))
            }
        }
    }
}
