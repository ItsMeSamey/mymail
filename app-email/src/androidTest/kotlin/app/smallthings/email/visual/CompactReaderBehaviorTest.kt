package app.smallthings.email.visual

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.LegacyMail
import kotlin.math.roundToInt
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.TouchInterceptView
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class CompactReaderBehaviorTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val nextSubject = "Compact reader next message"
    private val nextSender = "neighbor@example.invalid"
    private val nextRecipient = "reader@example.invalid"
    private val nextUid = "qa-compact-neighbor"
    private val nextBody = "Compact neighbor offline body."

    private fun assertTransparentRestingControl(view: View) {
        val name = view.resources.getResourceEntryName(view.id)
        val ripple = view.background as? RippleDrawable ?: error("$name lost its interaction feedback")
        val content = (0 until ripple.numberOfLayers).single { ripple.getId(it) != android.R.id.mask }
        val states = ripple.getDrawable(content) as StateListDrawable
        val selectedStates = if (Build.VERSION.SDK_INT >= 29 && view.id == R.id.flagged) listOf(false, true) else listOf(view.isSelected)
        for (selected in selectedStates) {
            val state = if (selected) intArrayOf(android.R.attr.state_enabled, android.R.attr.state_selected) else intArrayOf(android.R.attr.state_enabled)
            val resting = if (Build.VERSION.SDK_INT >= 29) {
                val index = (0 until states.stateCount).first { android.util.StateSet.stateSetMatches(states.getStateSet(it), state) }
                checkNotNull(states.getStateDrawable(index))
            } else {
                check(!view.isFocused && !view.isPressed) { "$name is not at rest" }
                states.current
            }
            val copy = checkNotNull(resting.constantState).newDrawable(view.resources).mutate()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(view.width * view.height)
            try {
                copy.state = state
                copy.setBounds(0, 0, view.width, view.height)
                copy.draw(Canvas(bitmap))
                bitmap.getPixels(pixels, 0, view.width, 0, 0, view.width, view.height)
            } finally {
                bitmap.recycle()
            }
            val painted = pixels.indexOfFirst { it ushr 24 != 0 }
            check(painted < 0) { "$name resting background painted at (${painted % view.width}, ${painted / view.width}), selected=$selected" }
        }
    }

    @Test fun heldDocumentReceiptsStayBoundToRendererAndNavigationAcrossDown() {
        val receipts = PassiveDocumentReceipts<Any>()
        val renderer = Any()
        val otherRenderer = Any()
        val first = READER_DOCUMENT_TOKEN + "1"
        val rebound = READER_DOCUMENT_TOKEN + "2"
        fun record(kind: String, token: String) =
            receipts.observe(renderer, "$PASSIVE_DOCUMENT_RECEIPT_PREFIX$kind|$token")
        fun owns(target: Any, token: String, url: String? = PASSIVE_INLINE_SENTINEL, original: String? = token) =
            receipts.owns(target, token, url, original, requiresInlineReceipt = true, allowsInlineSentinel = true)

        record("served-inline", first) // Arrives from the prediction before the first DOWN.
        val beforeDown = receipts.snapshot()
        receipts.requireRetained(beforeDown)
        check(owns(renderer, first))
        check(!owns(otherRenderer, first))
        check(!owns(renderer, rebound))
        check(!owns(renderer, first, original = rebound))
        record("served-inline", rebound) // An ordinary held/rebound document serves after DOWN.
        check(owns(renderer, rebound))
        check(owns(renderer, rebound, url = rebound))
        record("remote", rebound)
        check(!owns(renderer, rebound))
        check(!owns(renderer, rebound, url = rebound))
        check(owns(renderer, first))
        record("empty-inline", first)
        check(!owns(renderer, first))

        for (serial in 3..PASSIVE_DOCUMENT_CAP + 1) {
            record("served-inline", READER_DOCUMENT_TOKEN + serial)
        }
        check(receipts.overflow)
        check(!owns(renderer, first) && !owns(renderer, rebound))
    }

    @Test fun compactReaderAndPendingSwipe() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-compact-reader")
        val id = checkNotNull(args.getString("visualFixture"))
        val consentPlacement = args.getString("readerConsentPlacement") ?: "overflow"
        val footer = consentPlacement == "footer"
        val fallback = consentPlacement == "short-pane-overflow"
        val fallbackMaxHeightDp = if (fallback) checkNotNull(args.getString("readerShortPaneMaxHeightDp")).toInt() else 0
        if (fallback) check(fallbackMaxHeightDp in 1..400)
        check(footer || fallback || consentPlacement in setOf("overflow", "standalone-row"))
        val overflowConsent = fallback || consentPlacement == "overflow"
        val multipartMode = if (id in setOf("reader-compact-multipart-image-ltr", "reader-compact-multipart-image-rtl-2x")) {
            checkNotNull(args.getString("readerMultipartSwipe")).also {
                check(it == "baseline-native" || it == "passive-handoff")
            }
        } else {
            null
        }
        val plainBranch = "Compact alternative plain branch marker."
        val externalImageNeighbor = multipartMode != null || id == "reader-compact-external-image-ltr"
        val plainNeighbor = !externalImageNeighbor
        val observesPassiveRenderer = multipartMode != null || plainNeighbor
        check(externalImageNeighbor || id in setOf("reader-compact-ltr", "reader-compact-rtl", "reader-compact-rtl-2x"))
        val imageGeometry = if (externalImageNeighbor && footer) {
            "footer-equal"
        } else if (externalImageNeighbor && overflowConsent) {
            "overflow-equal"
        } else if (multipartMode != null) {
            "projected-equal"
        } else if (externalImageNeighbor) {
            checkNotNull(args.getString("readerExternalImageGeometry")).also {
                check(it == "baseline-shift" || it == "projected-equal")
            }
        } else {
            null
        }
        check(args.getString("visualSourceRevision")?.matches(Regex("[0-9a-f]{40}")) == true)
        val context = ins.targetContext
        val palette = args.getString("visualTheme")
        val largeArg = args.getString("visualReaderLargeText")
        val large = largeArg?.toBooleanStrict() ?: false
        check(largeArg == null || palette != null)
        if (palette != null) {
            check(palette == "light" || palette == "dark")
            check(((footer || fallback) && multipartMode != null) || id in setOf("reader-compact-ltr", "reader-compact-rtl", "reader-compact-rtl-2x"))
            check(!id.endsWith("-2x") || large)
        }
        fun config(resources: Resources) = resources.configuration.let {
            Triple(it.fontScale, it.uiMode and Configuration.UI_MODE_NIGHT_MASK, it.locales.toLanguageTags())
        }
        val appBefore = config(context.applicationContext.resources)
        val systemBefore = config(Resources.getSystem())
        fun noActivity() = ins.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.none { stage ->
                monitor.getActivitiesInStage(stage).any { it.packageName == context.packageName }
            })
        }
        VisualFixtureAdapter.assertEmptyFixture(context)
        noActivity()
        val session = HomeOverviewVisualFixtures.seed(context, populateInbox = false)
        try {
            PerfMail.BLOCKEDIMAGE.seed(session)
            val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            session.assertOwnedAccountsOnly()
            check(folder.getMessageServerIds().toSet() == setOf(PerfMail.BLOCKEDIMAGE.uid))
            val html = "<html><body><p>$nextBody</p><img src='https://reader-action.invalid/neighbor.png' alt=''></body></html>"
            val content = when {
                multipartMode != null -> listOf(
                    "Content-Type: multipart/alternative; boundary=qa-compact-alternative", "",
                    "--qa-compact-alternative", "Content-Type: text/plain; charset=utf-8",
                    "Content-Transfer-Encoding: 7bit", "", plainBranch,
                    "--qa-compact-alternative", "Content-Type: text/html; charset=utf-8",
                    "Content-Transfer-Encoding: 7bit", "", html, "--qa-compact-alternative--", "",
                )
                externalImageNeighbor -> listOf("Content-Type: text/html; charset=utf-8", "", html)
                else -> listOf("Content-Type: text/plain; charset=utf-8", "", nextBody)
            }
            val raw = (listOf("From: $nextSender", "To: $nextRecipient", "Subject: $nextSubject",
                "Date: Tue, 1 Jan 2030 11:00:00 +0000", "Message-ID: <compact-neighbor@example.invalid>",
                "MIME-Version: 1.0") + content)
                .joinToString("\r\n")
            val msg = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { uid = nextUid }
            runBlocking { folder.saveMessage(msg, MessageDownloadState.FULL) }
            val store = GlobalContext.get().get<LocalStoreProvider>().getInstance(session.accountId).getFolder("inbox")
            fun seen(uid: String) = checkNotNull(store.getMessage(uid)).isSet(Flag.SEEN)
            check(!seen(nextUid) && !seen(PerfMail.BLOCKEDIMAGE.uid))
            if (multipartMode != null) {
                val stored = checkNotNull(store.getSmallCachedHtmlForReader(nextUid)) {
                    "Fixture did not store a bounded, fully downloaded multipart alternative"
                }
                check(stored.isMimeType("multipart/alternative"))
            }
            val rtl = id.contains("-rtl")
            val direction = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            var directionAtDetach: Int? = null
            IsolatedVisualDisplay.runIfRequested {
                check(IsolatedVisualDisplay.isActive())
                var swipeSparesDispatched = 0
                var spareResetsCommitted = 0
                var spareCheckouts = 0
                val poolPhases = linkedSetOf<String>()
                val passiveMainFrames = PassiveDocumentReceipts<WebView>()
                if (observesPassiveRenderer) ins.runOnMainSync {
                    ReaderOpenQaTrace.observeForQa(includePassiveDocumentReceipts = true) { _, phase, renderer, _, _ ->
                        if (renderer != null) passiveMainFrames.observe(renderer, phase)
                        if (phase == "renderer-acquired-spare") spareCheckouts++
                        when (phase) {
                            "reader-idle-spare-dispatched" -> swipeSparesDispatched++
                            "spare-reset-committed" -> spareResetsCommitted++
                            "spare-warm-start", "spare-warm-dispatched", "renderer-new-start", "renderer-new-ready",
                            "renderer-acquired-spare", "reader-idle-spare-start" -> poolPhases.add(phase)
                            else -> Unit
                        }
                    }
                }
                val c = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val intent = session.homeIntent()
                if (palette != null) {
                    intent.putExtra(VisualLargeTextComponentFactory.COMPACT_EXTRA, id)
                    intent.putExtra("visualTheme", palette)
                    intent.putExtra(VisualLargeTextComponentFactory.NONCE_EXTRA, checkNotNull(args.getString("visualRouteNonce")))
                    intent.putExtra(VisualLargeTextComponentFactory.MODE_EXTRA, if (large)
                        VisualLargeTextComponentFactory.LARGE_TEXT_MODE else VisualLargeTextComponentFactory.REGULAR_TEXT_CONTROL)
                }
                val home = IsolatedVisualDisplay.startActivity(intent) as MessageHomeActivity
                val decor = home.window.decorView as ViewGroup
                c.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    if (id.endsWith("-2x")) check(home.resources.configuration.fontScale == 2f)
                    // This decor belongs to the private Activity. Keep its direction until it detaches,
                    // including when a failed assertion leaves the pager settling after a cancelled drag.
                    decor.layoutDirection = direction
                    decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(view: View) = Unit

                        override fun onViewDetachedFromWindow(view: View) {
                            directionAtDetach = view.layoutDirection
                            view.removeOnAttachStateChangeListener(this)
                        }
                    })
                }
                run {
                    session.assertOwnedAccountsOnly()
                    // The optimized target keeps these resources, even when R8 removes their generated fields.
                    fun targetResource(type: String, name: String): Int =
                        home.resources.getIdentifier(name, type, home.packageName).also {
                            check(it != 0) { "Missing target resource $type/$name" }
                        }
                    val recipientLabelId = c.onMain { targetResource("id", "recipient_names") }
                    val recipientFormatId = c.onMain { targetResource("string", "message_view_recipients_format") }
                    val dateLabelId = c.onMain { targetResource("id", "date") }
                    val consentLabel = c.onMain {
                        home.getString(targetResource("string", "message_view_show_remote_images_action"))
                    }
                    val footerId = if (footer || fallback) c.onMain { targetResource("id", "reader_footer_images") } else View.NO_ID
                    val actionId = if (footer) footerId else R.id.show_pictures
                    val consentRowId = if (!overflowConsent && !footer) c.onMain {
                        targetResource("id", "extra_header_container")
                    } else View.NO_ID
                    val consentMenuId = if (overflowConsent || footer) c.onMain {
                        targetResource("id", "show_remote_images_from_menu")
                    } else View.NO_ID
                    val accountBadgeId = if (overflowConsent) c.onMain { targetResource("id", "account_name") } else View.NO_ID
                    val overflowLabel = c.onMain {
                        home.getString(targetResource("string", "abc_action_menu_overflow_description"))
                    }
                    val toolbar = c.onMain { checkNotNull(home.findViewById<Toolbar>(R.id.toolbar)) }
                    fun visibleConsentItems(): List<MenuItem> = (0 until toolbar.menu.size())
                        .map(toolbar.menu::getItem)
                        .filter { it.isVisible && it.title?.toString() == consentLabel }
                    fun menuConsent(): MenuItem? {
                        val template = toolbar.menu.findItem(consentMenuId) ?: return null
                        if (!footer && !fallback) return template.takeIf {
                            it.isVisible && it.isEnabled && it.title?.toString() == consentLabel
                        }
                        if (template.isVisible) return null
                        return visibleConsentItems().singleOrNull()?.takeIf {
                            it.isEnabled && it.itemId != consentMenuId && toolbar.menu.findItem(it.itemId) === it
                        }
                    }
                    fun hasInlineConsent(page: View?) = page?.findViewById<View>(R.id.show_pictures)?.isShown == true
                    fun hasAccountBadge(page: View?) = page?.findViewById<View>(accountBadgeId)?.isShown == true
                    val list = await(c) { home.findViewById<ViewGroup>(R.id.message_list)?.takeIf(::visible) }
                    val row = await(c) {
                        (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { row ->
                            row.descendants.filterIsInstance<TextView>().any { visible(it) && it.text.toString().contains(PerfMail.BLOCKEDIMAGE.subject) }
                        }?.getChildAt(0)?.takeIf { visible(it) && it.isClickable }
                    }
                    c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); check(row.performClick()) }
                    fun pageWith(id: Int, text: String): ViewGroup? = decor.descendants.filterIsInstance<ViewGroup>().singleOrNull {
                        it.id == R.id.message_view && it.findViewById<TextView>(id)?.let { label ->
                            visible(label) && label.text.toString() == text
                        } == true
                    }
                    fun heading(sender: String): View? = home.findViewById<ViewGroup>(R.id.toolbar)?.descendants?.singleOrNull {
                        visible(it) && it.isClickable && it.contentDescription?.toString() == sender
                    }
                    var missing = emptyList<String>()
                    var first = await(c, onTimeout = {
                        val placement = if (fallback) c.onMain {
                            val page = pageWith(R.id.subject, PerfMail.BLOCKEDIMAGE.subject)
                            val pane = page?.findViewById<View>(R.id.message_scrollview)?.parent as? View
                            val strip = page?.findViewById<View>(footerId)
                            val template = toolbar.menu.findItem(consentMenuId)
                            " panePx=${pane?.width}x${pane?.height} density=${home.resources.displayMetrics.density}" +
                                " footerPresent=${strip != null} footerShown=${visible(strip)}" +
                                " templateVisible=${template?.isVisible} visibleConsentCount=${visibleConsentItems().size}" +
                                " enabledConsentCount=${visibleConsentItems().count { it.isEnabled }}"
                        } else ""
                        "Initial reader missing: ${missing.joinToString()}$placement"
                    }) {
                        val page = pageWith(R.id.subject, PerfMail.BLOCKEDIMAGE.subject)
                        val web = page?.findViewById<MessageWebView>(R.id.message_content)
                        val cover = page?.findViewById<View>(R.id.reader_pending_excerpt)
                        val consent = page?.findViewById<NativeXmlButton>(actionId)
                        val document = web?.committedReaderDocumentUrl
                        missing = buildList {
                            if (page == null) add("matchingSubjectPage")
                            if (!visible(web)) add("visibleWebView")
                            if (visible(cover)) add("retiredPendingCover")
                            if (web?.progress != 100) add("completeWebView")
                            if (document == null || web?.url != document) add("matchingReaderCommit")
                            if (web?.settings?.blockNetworkLoads != true) add("remoteLoadsBlocked")
                            // After commit the document CSP restricts images while the WebView permits local CID images.
                            if (web?.settings?.blockNetworkImage != false) add("localImagesEnabled")
                            if (overflowConsent) {
                                if (hasAccountBadge(page)) add("unexpectedAccountBadge")
                                if (hasInlineConsent(page)) add("standaloneConsentStillShown")
                                if (menuConsent() == null) add("selectedOverflowConsent")
                            } else {
                                if (!visible(consent)) add("visibleConsent")
                                if (consent?.isClickable != true) add("clickableConsent")
                                if (consent?.isEnabled != true) add("enabledConsent")
                                if (consent?.text?.toString() != consentLabel) add("matchingConsentLabel")
                            }
                            if (heading("fixture@example.invalid") == null) add("matchingSenderHeading")
                        }
                        page.takeIf { missing.isEmpty() }
                    }
                    c.onMain {
                        check(toolbar.layoutDirection == direction)
                        check(visible(checkNotNull(toolbar.findViewById<View>(R.id.delete))))
                        check(toolbar.descendants.any { visible(it) && it.contentDescription == overflowLabel && it.isEnabled })
                        check(visible(checkNotNull(first.findViewById<View>(R.id.flagged))))
                        check(!visible(first.findViewById(R.id.menu_primary_action)) && !visible(first.findViewById(R.id.menu_overflow)))
                        if (footer) {
                            check(!hasInlineConsent(first) && visibleConsentItems().isEmpty())
                            footerBounds(first, checkNotNull(first.findViewById(footerId)))
                        } else if (fallback) {
                            check(first.findViewById<View>(footerId) == null)
                            val pane = first.findViewById<View>(R.id.message_scrollview).parent as View
                            check(pane.height in 1..(fallbackMaxHeightDp * pane.resources.displayMetrics.density).roundToInt())
                        } else if (!overflowConsent) {
                            val header = first.findViewById<ViewGroup>(R.id.header_container)
                            check(header.findViewById<View>(R.id.show_pictures) === first.findViewById<View>(R.id.show_pictures))
                        }
                    }
                    var firstDocument = if (multipartMode == null) {
                        verifyBody(c, home, first, PerfMail.BLOCKEDIMAGE.text)
                    } else {
                        // WebView find-in-page can request scroll before the natural idle spare is observed.
                        c.onMain { checkNotNull(first.findViewById<MessageWebView>(R.id.message_content).committedReaderDocumentUrl) }
                    }
                    if (args.getString("readerParentViewTeardown") == "true") {
                        check(id == "reader-compact-ltr" && multipartMode == null)
                        val restoredId = c.onMain {
                            val manager = home.supportFragmentManager
                            val reader = manager.fragments.filterIsInstance<MessageViewContainerFragment>().single()
                            check(!manager.isStateSaved && reader.isAdded && reader.isResumed && reader.isActive)
                            val reference = reader.messageReference
                            val previousView = reader.requireView().findViewById<ViewGroup>(R.id.message_viewpager)
                            val previousList = previousView.getChildAt(0) as RecyclerView
                            val previousAdapter = checkNotNull(previousList.adapter)
                            val selectedId = checkNotNull(previousList.findContainingViewHolder(first)).itemId
                            check(selectedId != RecyclerView.NO_ID)
                            val fields = MessageViewContainerFragment::class.java.declaredFields
                            // This proof intentionally uses an unminified target.
                            val modelField = fields.single { it.name == "pager" }.apply { isAccessible = true }
                            val previousModel = checkNotNull(modelField.get(reader))
                            val objects = listOf(previousView, previousAdapter, previousModel)
                            fun retained(): List<Int> = objects.indices.filter { index ->
                                fields.any { field ->
                                    field.isAccessible = true
                                    field.get(reader) === objects[index]
                                }
                            }
                            check(retained() == listOf(0, 1, 2))
                            manager.beginTransaction().detach(reader).commitNow()
                            try {
                                check(reader.view == null && previousList.adapter == null)
                                check(retained().isEmpty()) { "Retained old parent view / adapter / model indices: ${retained()}" }
                                check(!reader.showPreviousMessage() && !reader.showNextMessage())
                            } finally {
                                manager.beginTransaction().attach(reader).commitNow()
                            }
                            check(reader.messageReference == reference)
                            check(reader.requireView().findViewById<ViewGroup>(R.id.message_viewpager) !== previousView)
                            selectedId
                        }
                        val before = first
                        first = await(c) {
                            val page = pageWith(R.id.subject, PerfMail.BLOCKEDIMAGE.subject) ?: return@await null
                            val pager = home.findViewById<ViewGroup>(R.id.message_viewpager) ?: return@await null
                            val list = pager.getChildAt(0) as RecyclerView
                            page.takeIf { it !== before && list.findContainingViewHolder(it)?.itemId == restoredId }
                        }
                        firstDocument = verifyBody(c, home, first, PerfMail.BLOCKEDIMAGE.text)
                    }
                    if (overflowConsent && !externalImageNeighbor) {
                        val item = c.onMain { checkNotNull(menuConsent()) }
                        verifyOverflowConsent(c, home, decor, toolbar, overflowLabel, consentLabel) {
                            val web = first.findViewById<MessageWebView>(R.id.message_content)
                            heading("fixture@example.invalid") != null && menuConsent() === item &&
                                web != null && web.committedReaderDocumentUrl == firstDocument && web.url == firstDocument &&
                                web.settings.blockNetworkLoads
                        }
                    }
                    fun verifyConfiguration(page: View, phase: String, document: String) {
                        if (palette == null) return
                        val evidence = c.onMain {
                            checkNotNull(IsolatedVisualDisplay.snapshot(home, decor))
                            val web = checkNotNull(page.findViewById<MessageWebView>(R.id.message_content))
                            val pager = checkNotNull(home.findViewById<View>(R.id.message_viewpager))
                            val dark = palette == "dark"
                            val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                            val scale = if (large) 2f else 1f
                            check(toolbar.layoutDirection == direction && pager.layoutDirection == direction)
                            check(visible(web) && web.url == document && web.committedReaderDocumentUrl == document)
                            check(web.settings.blockNetworkLoads)
                            for (surface in listOf(home, web.context)) {
                                check(config(surface.resources).first == scale && config(surface.resources).second == night)
                                check(surface.nativeThemeIsDark() == dark)
                            }
                            val colors = home.nativeColorScheme()
                            val bodyColors = web.context.nativeColorScheme()
                            check(colors.background == bodyColors.background && colors.onSurface == bodyColors.onSurface)
                            check(home.delegate.localNightMode == if (dark) androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                                else androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
                            val backgroundLuminance = androidx.core.graphics.ColorUtils.calculateLuminance(colors.background)
                            val inkLuminance = androidx.core.graphics.ColorUtils.calculateLuminance(colors.onSurface)
                            check(if (dark) inkLuminance > backgroundLuminance else inkLuminance < backgroundLuminance)
                            check(web.settings.textZoom == (scale * LegacyMail.fontSizes.messageViewContentAsPercent).roundToInt())
                            Bundle().apply {
                                putString("compactReaderConfiguration", phase)
                                putString("compactPalette", palette)
                                putInt("compactNightMode", config(home.resources).second)
                                putFloat("compactFontScale", home.resources.configuration.fontScale)
                                putInt("compactWebNightMode", config(web.resources).second)
                                putFloat("compactWebFontScale", web.resources.configuration.fontScale)
                                putString("compactLocaleTags", config(home.resources).third)
                                putInt("compactLayoutDirection", direction)
                                putInt("compactTextZoom", web.settings.textZoom)
                                putInt("compactBackground", colors.background)
                                putInt("compactOnSurface", colors.onSurface)
                            }
                        }
                        ins.sendStatus(0, evidence)
                    }
                    verifyConfiguration(first, "header", firstDocument)
                    c.captureActivity(home, "$id-header")
                    val pager = c.onMain { checkNotNull(home.findViewById<ViewGroup>(R.id.message_viewpager)) }
                    val pages = c.onMain { pager.descendants.filterIsInstance<RecyclerView>().first() }
                    fun centerPosition(): Int? = pages.findChildViewUnder(pages.width / 2f, pages.height / 2f)
                        ?.let(pages::getChildAdapterPosition)
                    val destinationIsNext = c.onMain {
                        when (centerPosition()) {
                            0 -> true
                            1 -> false
                            else -> error("Expected one of the two seeded pages")
                        }
                    }
                    val pagerBounds = Rect()
                    val track = c.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, decor)
                        check(pager.parent is TouchInterceptView && pager.rootView === decor)
                        check(pager.getGlobalVisibleRect(pagerBounds))
                        val web = checkNotNull(first.findViewById<WebView>(R.id.message_content))
                        check(generateSequence(web.parent) { it.parent }.any { it === pager })
                        Rect().also {
                            check(web.getGlobalVisibleRect(it) && it.intersect(pagerBounds))
                            check(it.width() >= pagerBounds.width() * .85f && it.height() > 0)
                        }
                    }
                    var down = 0L
                    fun touch(action: Int, fraction: Float) = c.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, decor)
                        check(pager.isAttachedToWindow && pager.layoutDirection == direction &&
                            pages.layoutDirection == direction && pager.rootView === decor &&
                            pager.windowToken === decor.windowToken && pager.parent is TouchInterceptView)
                        check(Rect().also { check(pager.getGlobalVisibleRect(it)) } == pagerBounds)
                        val reverse = if (destinationIsNext) rtl else !rtl
                        val x = track.left + (if (reverse) 1f - fraction else fraction) * track.width()
                        val y = track.exactCenterY()
                        check(pagerBounds.contains(x.toInt(), y.toInt()))
                        if (action == MotionEvent.ACTION_DOWN) {
                            down = SystemClock.uptimeMillis()
                            val web = checkNotNull(first.findViewById<WebView>(R.id.message_content))
                            check(Rect().also { check(web.getGlobalVisibleRect(it)) }.contains(x.toInt(), y.toInt()))
                        }
                        // Global visible rectangles are in decor coordinates. Preserve screen-space rawX/rawY
                        // for TouchInterceptView while dispatching the same event in the decor's local space.
                        val origin = IntArray(2).also(decor::getLocationOnScreen)
                        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                            x + origin[0], y + origin[1], 0)
                        try {
                            e.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
                            e.source = InputDevice.SOURCE_TOUCHSCREEN
                            check(decor.dispatchTouchEvent(e))
                        } finally { e.recycle() }
                    }
                    fun moveBetween(start: Float, end: Float) {
                        for (step in 1..12) {
                            SystemClock.sleep(16)
                            touch(MotionEvent.ACTION_MOVE, start + (end - start) * step / 12)
                        }
                    }
                    fun consentOn(page: ViewGroup): ConsentWitness? {
                        val button = page.findViewById<NativeXmlButton>(actionId)
                        if (button == null || !visible(button)) return null
                        if (footer) {
                            check(button.text.toString() == consentLabel && !hasInlineConsent(page))
                            val bounds = footerBounds(page, button)
                            return ConsentWitness(button, bounds.group.height(), button.isEnabled, button.isClickable, bounds)
                        }
                        val row = checkNotNull(page.findViewById<View>(consentRowId))
                        return ConsentWitness(button, row.height, button.isEnabled, button.isClickable)
                    }
                    var retainedConsentMenu: MenuItem? = null
                    var beforeCheckouts = 0
                    var beforeResets = 0
                    fun beginDrag() {
                        val beforeDown = c.onMain {
                            val receipts = passiveMainFrames.snapshot()
                            beforeCheckouts = spareCheckouts
                            beforeResets = spareResetsCommitted
                            if (overflowConsent) retainedConsentMenu = checkNotNull(menuConsent())
                            receipts
                        }
                        touch(MotionEvent.ACTION_DOWN, .9f)
                        c.onMain { passiveMainFrames.requireRetained(beforeDown) }
                    }
                    fun mainFrameCount(web: MessageWebView, kind: String) =
                        passiveMainFrames.count(web, web.committedReaderDocumentUrl, kind)
                    fun blockedMainFrames(web: MessageWebView) =
                        passiveMainFrames.blocked(web, web.committedReaderDocumentUrl)
                    fun ownsHeldDocumentUrl(web: WebView, document: String): Boolean =
                        passiveMainFrames.owns(
                            web, document, web.url, web.originalUrl,
                            requiresInlineReceipt = multipartMode == "passive-handoff",
                            allowsInlineSentinel = observesPassiveRenderer,
                        )

                    fun mainFrameObservation(web: MessageWebView): String {
                        val evidence = PASSIVE_FRAME_KINDS.joinToString(" ") { kind -> "$kind=${mainFrameCount(web, kind)}" }
                        return "passiveDocumentFrames(capPerKind=$PASSIVE_TRACE_CAP overflow=${passiveMainFrames.overflow} $evidence)"
                    }
                    fun recipientMetadata(page: ViewGroup): FullscreenRecipientMetadata? {
                        val sender = page.findViewById<TextView>(R.id.from)
                        val recipients = page.findViewById<TextView>(recipientLabelId)
                        val date = page.findViewById<TextView>(dateLabelId)
                        if (sender.visibility != View.GONE || sender.text.toString() != nextSender ||
                            !visible(recipients) || recipients.isClickable || recipients.isFocusable ||
                            date.visibility != View.VISIBLE || !date.isLaidOut || date.width <= 0 || date.height <= 0 ||
                            date.text.isBlank()
                        ) return null
                        val expected = page.context.getString(recipientFormatId, nextRecipient)
                        if (recipients.text.toString() != expected) return null
                        val node = recipients.createAccessibilityNodeInfo() ?: return null
                        if (!node.isVisibleToUser || node.text?.toString() != expected) return null
                        fun relativeBounds(view: View) = Rect(0, 0, view.width, view.height).also {
                            page.offsetDescendantRectToMyCoords(view, it)
                        }
                        return FullscreenRecipientMetadata(
                            expected, relativeBounds(recipients), date.text.toString(), relativeBounds(date),
                        )
                    }
                    fun heldDiagnostic(): String = c.onMain {
                        val destination = if (destinationIsNext) 1 else 0
                        val holder = pages.findViewHolderForAdapterPosition(destination)
                        val page = holder?.itemView?.findViewById<ViewGroup>(R.id.message_view)
                        val subject = page?.findViewById<TextView>(R.id.subject)
                        val sender = page?.findViewById<TextView>(R.id.from)
                        val slot = page?.findViewById<View>(R.id.reader_body_slot)
                        val cover = page?.findViewById<TextView>(R.id.reader_pending_excerpt)
                        val clipped = Rect()
                        val exposedWidth = if (page?.getGlobalVisibleRect(clipped) == true) clipped.width() else 0
                        val renderers = page?.descendants?.filterIsInstance<MessageWebView>()?.toList().orEmpty()
                        val currentMenu = if (overflowConsent) menuConsent() else null
                        buildString {
                            append(" dest=$destination center=${centerPosition()} scroll=${pages.scrollState}")
                            append(" holders=${pages.childCount} targetHolder=${holder != null} targetPage=${page != null}")
                            append(" exposedWidth=$exposedWidth pagerWidth=${pager.width}")
                            append(" targetSubject=${subject?.text?.toString() == nextSubject}/${visible(subject)}")
                            append(" header=${visible(page?.findViewById(R.id.header_container))}")
                            append(" targetSender=${sender?.text?.toString() == nextSender}/${visible(sender)}")
                            append(" targetRecipients=${page?.let(::recipientMetadata) != null}")
                            append(" originHeading=${heading("fixture@example.invalid") != null} targetHeading=${heading(nextSender) != null}")
                            append(" menuPresent=${currentMenu != null} menuSame=${currentMenu != null && currentMenu === retainedConsentMenu}")
                            append(" popup=${toolbar.isOverflowMenuShowing} badge=${hasAccountBadge(page)} inline=${hasInlineConsent(page)}")
                            append(" cover=${visible(cover)} plainExcerpt=${cover?.text?.toString() == plainBranch}")
                            append(" htmlExcerpt=${cover?.text?.toString() == nextBody}")
                            append(" acquired=${spareCheckouts - beforeCheckouts} resets=${spareResetsCommitted - beforeResets}")
                            if (footer) {
                                val action = page?.findViewById<View>(actionId)
                                val viewport = page?.findViewById<View>(R.id.message_scrollview)
                                val parent = viewport?.parent as? ViewGroup
                                val group = if (parent != null && viewport != null) {
                                    parent.getChildAt(parent.indexOfChild(viewport) + 1) as? ViewGroup
                                } else null
                                fun bounds(node: View?): Rect? {
                                    if (node == null || page == null) return null
                                    return Rect(0, 0, node.width, node.height).also {
                                        page.offsetDescendantRectToMyCoords(node, it)
                                    }
                                }
                                val actionRect = bounds(action)
                                val groupRect = bounds(group)
                                val viewportRect = bounds(viewport)
                                append(" footerActionPresent=${action != null} footerActionShown=${visible(action)}")
                                append(" footerActionEnabled=${action?.isEnabled} footerActionClickable=${action?.isClickable}")
                                append(" footerActionLabelMatches=${(action as? NativeXmlButton)?.text?.toString() == consentLabel}")
                                append(" footerGroupOwnsAction=${action != null && group?.findViewById<View>(actionId) === action}")
                                append(" footerViewportRect=${viewportRect?.flattenToString()}")
                                append(" footerGroupRect=${groupRect?.flattenToString()} footerActionRect=${actionRect?.flattenToString()}")
                                append(" footerPageWidth=${page?.width} footerPageHeight=${page?.height}")
                            }
                            append(" webCount=${renderers.size}")
                            for (web in renderers.take(2)) {
                                val committed = web.committedReaderDocumentUrl
                                append(" [slot=${web.parent === slot} visible=${visible(web)} progress=${web.progress}")
                                append(" committed=${committed != null} matchingUrl=${committed != null && web.url == committed}")
                                append(" ${readerUrlObservation(web)} ${mainFrameObservation(web)}")
                                append(" blocked=${web.settings.blockNetworkLoads} focusable=${web.isFocusable}")
                                append(" longClick=${web.isLongClickable} inertA11y=${web.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS}]")
                            }
                        }
                    }
                    fun readPending(requireOwnedDocument: Boolean): PendingReader? {
                        val page = pageWith(R.id.subject, nextSubject) ?: return null
                        val header = page.findViewById<ViewGroup>(R.id.header_container)
                        val sender = header.findViewById<TextView>(R.id.from)
                        if (!visible(header) || sender.text.toString() != nextSender ||
                            heading("fixture@example.invalid") == null || heading(nextSender) != null
                        ) return null
                        if (multipartMode == "baseline-native") {
                            if (!visible(sender)) return null
                        } else if (recipientMetadata(page) == null) return null
                        if (overflowConsent && (hasAccountBadge(page) || hasInlineConsent(page) || menuConsent() !== retainedConsentMenu ||
                                toolbar.isOverflowMenuShowing)) return null
                        if (fallback && page.findViewById<View>(footerId) != null) return null
                        val consent = if (externalImageNeighbor && !overflowConsent) consentOn(page) else null
                        val visibleRenderers = page.descendants.filterIsInstance<MessageWebView>().filter(::visible).toList()
                        if (observesPassiveRenderer && visibleRenderers.size > 1) return null
                        val web = visibleRenderers.singleOrNull()
                        if (web != null) {
                            val document = web.committedReaderDocumentUrl?.takeIf { it.startsWith(READER_DOCUMENT_TOKEN) } ?: return null
                            if (!web.settings.blockNetworkLoads) return null
                            if (requireOwnedDocument && !ownsHeldDocumentUrl(web, document)) return null
                            if (observesPassiveRenderer && (web.parent !== page.findViewById<View>(R.id.reader_body_slot) ||
                                    visible(page.findViewById(R.id.reader_pending_excerpt)))) return null
                            return PendingReader(page, readerGeometry(page, web), web, consent, document)
                        }
                        // Find the body text without depending on a resource absent from the baseline.
                        val preview = page.descendants.filterIsInstance<TextView>().singleOrNull {
                            visible(it) && (multipartMode == null || it.id == R.id.reader_pending_excerpt) &&
                                (it.text.toString() == nextBody ||
                                multipartMode != null && it.text.toString() == plainBranch)
                        } ?: return null
                        val coverBounds = Rect()
                        val viewportBounds = Rect()
                        val viewport = page.findViewById<View>(R.id.message_scrollview)
                        if (!preview.getGlobalVisibleRect(coverBounds) ||
                            !viewport.getGlobalVisibleRect(viewportBounds) ||
                            coverBounds.bottom != viewportBounds.bottom
                        ) return null
                        return PendingReader(page, readerGeometry(page, preview), null, consent)
                    }
                    fun readRequiredPending(requireOwnedDocument: Boolean = true): PendingReader? =
                        readPending(requireOwnedDocument)?.takeIf { pending ->
                            if (multipartMode != null && !overflowConsent) {
                                val consent = pending.consent ?: return@takeIf false
                                if (consent.enabled || consent.clickable || consent.height <= 0) return@takeIf false
                            }
                            val web = pending.web
                            when {
                                multipartMode == "baseline-native" -> web == null
                                web == null -> multipartMode == null
                                observesPassiveRenderer -> !web.isFocusable && !web.isLongClickable &&
                                    web.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                else -> true
                            }
                        }
                    fun verifyHeldInlineBody(expected: PendingReader): HeldInlineWitness {
                        val web = checkNotNull(expected.web)
                        val token = checkNotNull(expected.document)
                        fun ownsDocument(): Boolean {
                            IsolatedVisualDisplay.checkActivity(home)
                            val current = readRequiredPending() ?: return false
                            return current.page === expected.page && current.web === web && current.document == token &&
                                current.geometry == expected.geometry && current.consent == expected.consent
                        }
                        val html = probeBodyText(c, web, nextBody, ::ownsDocument)
                        val alternate = if (multipartMode == "passive-handoff") {
                            probeBodyText(c, web, plainBranch, ::ownsDocument)
                        } else null
                        val origin = probeBodyText(c, web, PerfMail.BLOCKEDIMAGE.text, ::ownsDocument)
                        check(html == 1 && (alternate == null || alternate == 0) && origin == 0) {
                            "Held inline body text mismatch target=$html alternate=$alternate origin=$origin"
                        }
                        return c.onMain {
                            check(ownsDocument())
                            HeldInlineWitness(token, if (web.url == token) "token" else "inline-sentinel",
                                mainFrameCount(web, "served-inline"), blockedMainFrames(web), html, alternate, origin)
                        }
                    }
                    fun probeHeldUrlMismatch(phase: String): String {
                        if (multipartMode != "passive-handoff" && !plainNeighbor) return ""
                        return runCatching {
                            val (pending, web, document) = c.onMain {
                                IsolatedVisualDisplay.checkActivity(home)
                                val observed = readRequiredPending(requireOwnedDocument = false) ?: return@onMain null
                                val renderer = observed.web ?: return@onMain null
                                val token = observed.document ?: return@onMain null
                                Triple(observed, renderer, token)
                            } ?: return " providerUrlMismatchProbe=not-eligible"

                            fun ownsDocument(): Boolean {
                                val current = readRequiredPending(requireOwnedDocument = false)
                                return current != null && current.page === pending.page && current.web === web &&
                                    web.committedReaderDocumentUrl == document
                            }

                            val before = c.onMain {
                                check(ownsDocument())
                                "urlEligible=${ownsHeldDocumentUrl(web, document)} ${readerUrlObservation(web)}"
                            }
                            // A timeout may still have an owned renderer even if a stricter fixture check failed.
                            // Capture before find-in-page changes the viewport.
                            val captured = runCatching {
                                c.captureActivity(home, "$id-url-mismatch-$phase")
                                c.onMain { check(ownsDocument()) }
                            }.isSuccess
                            fun matchCount(marker: String): String = runCatching {
                                probeBodyText(c, web, marker, ::ownsDocument).toString()
                            }.getOrElse { "unavailable(${it.javaClass.simpleName})" }

                            val htmlMatches = matchCount(nextBody)
                            val plainMatches = matchCount(plainBranch)
                            val originMatches = matchCount(PerfMail.BLOCKEDIMAGE.text)
                            val (retained, after) = c.onMain {
                                IsolatedVisualDisplay.checkActivity(home)
                                ownsDocument() to "${readerUrlObservation(web)} ${mainFrameObservation(web)}"
                            }
                            " providerUrlMismatchProbe=$phase captured=$captured " +
                                "htmlMatches=$htmlMatches plainMatches=$plainMatches originMatches=$originMatches " +
                                "ownerAndCommitRetained=$retained before=[$before] after=[$after]"
                        }.getOrElse { " providerUrlMismatchProbe=$phase failed=${it.javaClass.simpleName}" }
                    }
                    var heldTimeoutPhase: String? = null
                    fun heldTimeoutDiagnostic(phase: String): String {
                        heldTimeoutPhase = phase
                        val observations = heldDiagnostic()
                        // Report the failed condition before find-in-page or ACTION_CANCEL moves the pager.
                        ins.sendStatus(0, Bundle().apply {
                            putString("compactReaderHeldTimeout", "phase=$phase$observations")
                        })
                        return observations + probeHeldUrlMismatch(phase)
                    }
                    fun cancelDrag(fraction: Float) {
                        touch(MotionEvent.ACTION_CANCEL, fraction)
                        heldTimeoutPhase?.let { phase ->
                            ins.sendStatus(0, Bundle().apply { putString("compactReaderTimeoutCancel", phase) })
                        }
                    }
                    if (multipartMode != null) {
                        var lastDispatches = -1
                        var lastScrollState = -1
                        await(c, onTimeout = {
                            c.onMain {
                                val scroll = first.findViewById<View>(R.id.message_scrollview)
                                val list = home.supportFragmentManager.fragments.filterIsInstance<MessageListFragmentBridgeContract>()
                                    .singleOrNull()?.legacyViewModel?.getMessageListLiveData()?.value
                                fun threadCount(uid: String) = list?.messageListItems?.singleOrNull { it.messageUid == uid }?.threadCount
                                "Production idle swipe spare did not dispatch before the gesture: " +
                                    "lastDispatches=$lastDispatches lastRecyclerScrollState=$lastScrollState pool=$poolPhases " +
                                    "timeoutThreaded=${list?.showingThreadedList} selectedThreadCount=${threadCount(PerfMail.BLOCKEDIMAGE.uid)} " +
                                    "neighborThreadCount=${threadCount(nextUid)} pages=${pages.adapter?.itemCount} " +
                                    "focus=${pager.hasWindowFocus()} pagerLayout=${pager.isLayoutRequested} " +
                                    "readerLayout=${first.isLayoutRequested} scroll=${scroll?.scrollX},${scroll?.scrollY}"
                            }
                        }) {
                            lastDispatches = swipeSparesDispatched
                            lastScrollState = pages.scrollState
                            true.takeIf { lastDispatches > 0 && lastScrollState == RecyclerView.SCROLL_STATE_IDLE }
                        }
                    }
                    val heldAt = .144f
                    val cancelAt = .56f
                    val cancelled = if (multipartMode != null) {
                        val originPage = c.onMain { centerPosition() }
                        val resetsBefore = c.onMain { spareResetsCommitted }
                        beginDrag()
                        val witness = try {
                            moveBetween(.9f, heldAt)
                            val held = await(c, onTimeout = {
                                "Multipart target did not expose the expected cancelled-drag body" +
                                    heldTimeoutDiagnostic("cancelled")
                            }, read = { readRequiredPending() })
                            check(!seen(nextUid))
                            val document = held.web?.let { verifyHeldInlineBody(held) }
                            // Return below the pager commit threshold while keeping the same target and pointer.
                            moveBetween(heldAt, cancelAt)
                            held to document
                        } finally {
                            cancelDrag(cancelAt)
                        }
                        await(c, onTimeout = { "Cancelled gesture did not restore the initial page and retire the passive lease" }) {
                            val web = witness.first.web
                            val retired = web == null || web.committedReaderDocumentUrl == null &&
                                web.parent !== witness.first.page.findViewById<View>(R.id.reader_body_slot) &&
                                spareResetsCommitted > resetsBefore
                            true.takeIf {
                                pages.scrollState == RecyclerView.SCROLL_STATE_IDLE && centerPosition() == originPage &&
                                    heading("fixture@example.invalid") != null && heading(nextSender) == null && retired
                            }
                        }
                        check(!seen(nextUid))
                        witness
                    } else null

                    beginDrag()
                    var released = false
                    var passiveDocument: String? = null
                    var retriedInline: HeldInlineWitness? = null
                    val pending: PendingReader
                    val pendingRecipients: FullscreenRecipientMetadata?
                    try {
                        moveBetween(.9f, heldAt)
                        val exposed = await(
                            c,
                            onTimeout = { "Neighbor did not expose its pending header, body and image-policy geometry" +
                                if (observesPassiveRenderer) heldTimeoutDiagnostic("retry") else "" },
                            read = { readRequiredPending() },
                        )
                        if (multipartMode == "baseline-native") {
                            val holdDeadline = SystemClock.uptimeMillis() + 750
                            while (SystemClock.uptimeMillis() < holdDeadline) {
                                c.onMain { checkNotNull(readRequiredPending()) }
                                SystemClock.sleep(20)
                            }
                        }
                        check(!seen(nextUid))
                        c.captureActivity(home, "$id-loading-shell")
                        if (multipartMode != null) {
                            // Find-in-page can paint the still-visible outgoing document during the held swipe.
                            check(verifyBody(c, home, first, PerfMail.BLOCKEDIMAGE.text) == firstDocument)
                        }
                        pending = if (plainNeighbor && exposed.web == null) {
                            await(c, onTimeout = { "Plain neighbor changed its visible body during capture" +
                                heldTimeoutDiagnostic("retry") }) { readRequiredPending() }
                        } else c.onMain { checkNotNull(readRequiredPending()) }
                        check(pending.page === exposed.page && pending.geometry == exposed.geometry && pending.consent == exposed.consent)
                        if (!plainNeighbor || exposed.web != null) {
                            check(pending.web === exposed.web && pending.document == exposed.document)
                        }
                        if (multipartMode == "passive-handoff") {
                            val (previous, previousInline) = checkNotNull(cancelled)
                            val inline = verifyHeldInlineBody(pending)
                            check(pending.web === previous.web && inline.token != checkNotNull(previousInline).token)
                            retriedInline = inline
                            passiveDocument = inline.token
                        } else if (pending.web != null) {
                            passiveDocument = if (plainNeighbor) verifyHeldInlineBody(pending).token else
                                verifyBody(c, home, pending.page, nextBody, pending.web)
                        }
                        pendingRecipients = if (multipartMode == "baseline-native") null else c.onMain {
                            checkNotNull(recipientMetadata(pending.page))
                        }
                        check(!seen(nextUid))
                        touch(MotionEvent.ACTION_UP, heldAt)
                        released = true
                    } finally {
                        if (!released) cancelDrag(heldAt)
                    }
                    val destination = if (destinationIsNext) 1 else 0
                    await(c, onTimeout = { "Reader pager did not settle on $destination" }) {
                        true.takeIf {
                            pages.scrollState == RecyclerView.SCROLL_STATE_IDLE && !pages.isLayoutRequested &&
                                centerPosition() == destination && pages.layoutDirection == direction
                        }
                    }
                    val next = await(c) { pageWith(R.id.subject, nextSubject)?.takeIf {
                        val web = it.findViewById<MessageWebView>(R.id.message_content)
                        val document = web?.committedReaderDocumentUrl
                        val exclusive = !observesPassiveRenderer || it.descendants.filterIsInstance<MessageWebView>()
                            .singleOrNull(::visible) === web
                        web != null && document != null && visible(web) && web.url == document && web.progress == 100 &&
                            exclusive && web.contentHeight > 0 && heading(nextSender) != null &&
                            !visible(it.findViewById(R.id.reader_pending_excerpt))
                    } }
                    val activeDocument = verifyBody(c, home, next, nextBody, excludedMarkers = when {
                        multipartMode != null -> listOf(plainBranch, PerfMail.BLOCKEDIMAGE.text)
                        plainNeighbor -> listOf(PerfMail.BLOCKEDIMAGE.text)
                        else -> emptyList()
                    })
                    val handoff = c.onMain {
                        val active = checkNotNull(next.findViewById<MessageWebView>(R.id.message_content))
                        when {
                            pending.web == null -> "native-excerpt"
                            pending.web !== active -> "different-renderer"
                            else -> {
                                check(active.committedReaderDocumentUrl == activeDocument && activeDocument != passiveDocument)
                                "same-renderer-fresh-document"
                            }
                        }
                    }
                    when (multipartMode) {
                        "passive-handoff" -> check(handoff == "same-renderer-fresh-document")
                        "baseline-native" -> check(handoff == "native-excerpt")
                    }
                    val (settled, selectedConsent) = c.onMain {
                        val web = checkNotNull(next.findViewById<MessageWebView>(R.id.message_content))
                        check(web.settings.blockNetworkLoads)
                        check(next === pending.page)
                        if (pendingRecipients != null) {
                            check(pendingRecipients == recipientMetadata(next)) { "Recipient row changed at handoff" }
                        }
                        if (footer || fallback) {
                            val subject = next.findViewById<View>(R.id.subject)
                            val star = next.findViewById<View>(R.id.flagged)
                            check(visible(star) && visible(subject) && subject.parent === star.parent)
                            check((star.parent as View).background == null) { "Subject and star have a painted container" }
                            assertTransparentRestingControl(subject)
                            assertTransparentRestingControl(star)
                            val decoded = checkNotNull(next.findViewById<ViewGroup>(R.id.message_container).getChildAt(0)) as ViewGroup
                            check(decoded.findViewById<View>(R.id.message_content) === web)
                            check(next.descendants.filterIsInstance<MessageWebView>().single(::visible) === web)
                            check(web.committedReaderDocumentUrl == activeDocument && web.settings.blockNetworkLoads)
                        }
                        if (footer) check(visibleConsentItems().isEmpty() && !hasInlineConsent(next))
                        if (fallback) check(next.findViewById<View>(footerId) == null)
                        if (overflowConsent) check(!hasAccountBadge(next) && !hasInlineConsent(next))
                        readerGeometry(next, web) to (if (externalImageNeighbor && !overflowConsent) consentOn(next) else null)
                    }
                    if (imageGeometry != null) {
                        c.onMain { assertExternalImageGeometry(imageGeometry, pending, settled, selectedConsent) }
                    } else {
                        check(pending.geometry == settled) {
                            "Neighbor geometry changed at handoff. Pending=${pending.geometry} settled=$settled"
                        }
                    }
                    if (overflowConsent && externalImageNeighbor) {
                        val item = await(c, onTimeout = { "Selected neighbor did not publish its own overflow consent" }) {
                            menuConsent()?.takeIf {
                                it !== retainedConsentMenu && (!fallback || toolbar.menu.findItem(checkNotNull(retainedConsentMenu).itemId) == null)
                            }
                        }
                        val capturePopup: ((ViewGroup, org.json.JSONObject) -> Unit)? = if (fallback) { popup, reach ->
                            val pane = c.onMain { next.findViewById<View>(R.id.message_scrollview).parent as View }
                            fun witness() = c.onMain {
                                val evidence = org.json.JSONObject(checkNotNull(IsolatedVisualDisplay.snapshot(home, popup)))
                                check(evidence.getString("nonce") == args.getString("visualRouteNonce"))
                                val density = pane.resources.displayMetrics
                                check(pane.height in 1..(fallbackMaxHeightDp * density.density).roundToInt())
                                check(next.findViewById<View>(footerId) == null && menuConsent() === item)
                                evidence.put("popupOwner", "neighbor").put("paneHeightPx", pane.height)
                                    .put("paneMaxHeightDp", fallbackMaxHeightDp).put("popupWidthPx", popup.width)
                                    .put("popupHeightPx", popup.height).put("reachability", reach)
                            }
                            val before = witness()
                            val png = c.captureViewWindow(home, popup, "$id-overflow")
                            val after = witness()
                            check(before.toString() == after.toString())
                            ins.sendStatus(0, Bundle().apply {
                                putString("compactReaderFallbackPopup", after.put("capture", png.name).toString())
                            })
                        } else null
                        verifyOverflowConsent(c, home, decor, toolbar, overflowLabel, consentLabel, capturePopup,
                            if (fallback) "$id-overflow-failure" else null) {
                            val web = next.findViewById<MessageWebView>(R.id.message_content)
                            heading(nextSender) != null && heading("fixture@example.invalid") == null && menuConsent() === item &&
                                web != null && web.committedReaderDocumentUrl == activeDocument && web.url == activeDocument &&
                                web.settings.blockNetworkLoads
                        }
                    } else if (overflowConsent) {
                        c.onMain {
                            if (fallback) check(visibleConsentItems().isEmpty())
                            else check(toolbar.menu.findItem(consentMenuId)?.isVisible != true)
                        }
                    }
                    val deadline = SystemClock.uptimeMillis() + 3_000
                    while (!seen(nextUid) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(20)
                    check(seen(nextUid))
                    if (palette != null) {
                        verifyConfiguration(next, "settled", activeDocument)
                        c.captureActivity(home, "$id-settled")
                        verifyConfiguration(next, "settled-confirmed", activeDocument)
                    }
                    c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); home.onBackPressedDispatcher.onBackPressed() }
                    await(c) { home.findViewById<ViewGroup>(R.id.message_list)?.takeIf {
                        visible(it) && heading(nextSender) == null && decor.hasWindowFocus() &&
                            it.descendants.filterIsInstance<TextView>().any { v -> visible(v) && v.text.toString().contains(nextSubject) }
                    } }
                    ins.sendStatus(0, Bundle().apply {
                        putString("compactReaderHandoff", handoff)
                        if (pendingRecipients != null) putBoolean("compactReaderRecipientParity", true)
                        putString("compactReader", "selector=$id header=true pendingUnread=true settled=true geometry=$settled back=true")
                        if (multipartMode != null) putString("compactReaderMultipart", "mode=$multipartMode cancelledUnread=true " +
                            "sameTargetRetry=true htmlPartOnly=true imageConsentInertWhilePending=true handoff=$handoff")
                        if (multipartMode == "passive-handoff") putString("compactReaderPassiveInline",
                            "cancelled=${checkNotNull(cancelled?.second).receipt()} retry=${checkNotNull(retriedInline).receipt()}")
                        if (footer) putString("compactReaderConsent", "placement=footer geometry=${selectedConsent?.footer} handoff=$handoff")
                        if (overflowConsent) putString("compactReaderConsent", "placement=$consentPlacement pendingTargetAction=false " +
                            "popupActionEnabled=true popupActionActivated=false popupOwner=${if (externalImageNeighbor) "neighbor" else "initial"}")
                    })
                }
            }
            ins.runOnMainSync {
                check(directionAtDetach == direction) {
                    "Owned reader decor detached with layout direction $directionAtDetach, expected $direction"
                }
            }
        } finally {
            try {
                if (observesPassiveRenderer) ins.runOnMainSync { ReaderOpenQaTrace.observeForQa(null) }
                noActivity()
            } finally { session.close() }
            if (palette != null) {
                val appAfter = config(context.applicationContext.resources)
                val systemAfter = config(Resources.getSystem())
                check(appAfter == appBefore && systemAfter == systemBefore)
                ins.sendStatus(0, Bundle().apply {
                    putString("compactApplicationBefore", appBefore.toString())
                    putString("compactApplicationAfter", appAfter.toString())
                    putString("compactSystemBefore", systemBefore.toString())
                    putString("compactSystemAfter", systemAfter.toString())
                })
            }
        }
    }

    private data class PendingReader(
        val page: ViewGroup,
        val geometry: ReaderGeometry,
        val web: MessageWebView?,
        val consent: ConsentWitness?,
        val document: String? = null,
    )

    private data class HeldInlineWitness(
        val token: String,
        val publicUrlKind: String,
        val served: Int,
        val blocked: Int,
        val html: Int,
        val alternate: Int?,
        val origin: Int,
    ) {
        fun receipt() = "$publicUrlKind,served=$served,blocked=$blocked,html=$html,plain=${checkNotNull(alternate)},origin=$origin"
    }

    private data class ConsentWitness(val view: View, val height: Int, val enabled: Boolean, val clickable: Boolean, val footer: FooterBounds? = null)

    private data class FooterBounds(val viewport: Rect, val group: Rect, val action: Rect)

    private fun footerBounds(page: ViewGroup, action: View): FooterBounds {
        val scroll = checkNotNull(page.findViewById<View>(R.id.message_scrollview))
        val parent = scroll.parent as ViewGroup
        val group = parent.getChildAt(parent.indexOfChild(scroll) + 1) as ViewGroup
        check(group.findViewById<View>(action.id) === action)
        fun rect(view: View) = Rect(0, 0, view.width, view.height).also {
            page.offsetDescendantRectToMyCoords(view, it)
        }
        val bounds = FooterBounds(rect(scroll), rect(group), rect(action))
        check(bounds.viewport.height() > 0 && bounds.viewport.bottom <= bounds.group.top)
        check(bounds.group.contains(bounds.action) && bounds.action.height() > 0)
        check(Rect(0, 0, page.width, page.height).contains(bounds.group))
        return bounds
    }

    private data class FullscreenRecipientMetadata(
        val label: String,
        val recipients: Rect,
        val dateLabel: String,
        val date: Rect,
    )

    private data class ReaderGeometry(
        val header: Rect,
        val subject: Rect,
        val participants: Rect,
        val bodyLeft: Int,
        val bodyTop: Int,
        val bodyWidth: Int,
    )

    private fun assertExternalImageGeometry(
        mode: String,
        pending: PendingReader,
        selected: ReaderGeometry,
        consent: ConsentWitness?,
    ) {
        val before = pending.geometry
        val bodyDelta = selected.bodyTop - before.bodyTop
        val headerDelta = selected.header.height() - before.header.height()
        ins.sendStatus(0, Bundle().apply {
            putString("readerExternalImageGeometry", mode)
            putBoolean("pendingImageConsent", pending.consent != null)
            putInt("pendingBodyTopPx", before.bodyTop)
            putInt("selectedBodyTopPx", selected.bodyTop)
            putInt("bodyDeltaPx", bodyDelta)
            putInt("headerDeltaPx", headerDelta)
            putInt("selectedConsentHeightPx", consent?.height ?: 0)
        })
        if (mode == "overflow-equal") {
            check(pending.consent == null && consent == null && before == selected) {
                "Overflow consent changed the header or body geometry. Pending=$before selected=$selected"
            }
            return
        }
        checkNotNull(consent) { "The selected reader did not show blocked-image consent" }
        check(consent.height > 0 && consent.enabled && consent.clickable)
        if (mode == "footer-equal") {
            val held = checkNotNull(pending.consent)
            check(!held.enabled && !held.clickable && held.view !== consent.view)
            check(!held.view.isAttachedToWindow && !held.view.isClickable && !held.view.isEnabled)
            val shown = Rect()
            check(consent.view.getLocalVisibleRect(shown) && shown == Rect(0, 0, consent.view.width, consent.view.height))
            check(consent.view.isAttachedToWindow && held.footer != null && held.footer == consent.footer)
            check(before == selected)
            return
        }
        if (mode == "baseline-shift") {
            check(pending.consent == null && bodyDelta == consent.height && headerDelta == consent.height)
            val selectedWithoutConsent = selected.copy(
                header = Rect(selected.header).apply { bottom -= consent.height },
                bodyTop = selected.bodyTop - consent.height,
            )
            check(before == selectedWithoutConsent) {
                "Additional geometry changed beyond the consent row. Pending=$before selected=$selected"
            }
        } else {
            val prepared = checkNotNull(pending.consent) { "Pending image consent did not appear in the held swipe" }
            check(prepared.view === consent.view && prepared.height == consent.height && !prepared.enabled && !prepared.clickable)
            check(before == selected) { "Neighbor geometry changed at handoff. Pending=$before selected=$selected" }
        }
    }

    private data class ViewportClip(val rawLocal: Rect?, val expected: Rect, val drawn: Rect)

    private fun viewportClip(bounds: Rect, viewport: Rect, view: View): ViewportClip {
        val local = Rect()
        return viewportClip(bounds, viewport, local.takeIf { view.getLocalVisibleRect(it) })
    }

    private fun viewportClip(bounds: Rect, viewport: Rect, rawLocal: Rect?): ViewportClip {
        fun intersect(first: Rect, second: Rect) = Rect(first).apply {
            if (!intersect(second)) setEmpty()
        }
        val expected = intersect(bounds, viewport)
        // NativeVerticalViewport clips vertically via its RenderNode outline or software canvas.
        val hierarchy = rawLocal?.let { Rect(it).apply { offset(bounds.left, bounds.top) } } ?: Rect()
        return ViewportClip(rawLocal, expected, intersect(intersect(hierarchy, bounds), viewport))
    }

    private fun checkViewportClipControls() {
        val viewport = Rect(2, 10, 102, 70)
        val below = Rect(2, 60, 102, 85)
        val expected = Rect(2, 60, 102, 70)
        // A raw rect can include the 15 px that the viewport's draw clip hides.
        check(viewportClip(below, viewport, Rect(0, 0, 100, 25)).drawn == expected)
        check(viewportClip(below, viewport, Rect(0, 0, 100, 10)).drawn == expected)
        for (missing in listOf(null, Rect(0, 0, 100, 9), Rect(1, 0, 100, 25))) {
            val clip = viewportClip(below, viewport, missing)
            check(clip.drawn != clip.expected)
        }
        val fullyAbove = viewportClip(Rect(2, -20, 102, 0), viewport, Rect(0, 0, 100, 20))
        check(fullyAbove.drawn.isEmpty && fullyAbove.expected.isEmpty)
    }

    private fun verifyOverflowConsent(
        c: WindowCapture,
        home: MessageHomeActivity,
        decor: ViewGroup,
        toolbar: Toolbar,
        overflowLabel: String,
        consentLabel: String,
        capturePopup: ((ViewGroup, org.json.JSONObject) -> Unit)? = null,
        failureCaptureId: String? = null,
        ownsSelectedReader: () -> Boolean,
    ) {
        c.onMain {
            check(ownsSelectedReader() && !toolbar.isOverflowMenuShowing)
            val description = toolbar.descendants.single {
                visible(it) && it.isEnabled && it.contentDescription?.toString() == overflowLabel
            }
            val overflow = generateSequence(description) { it.parent as? View }.takeWhile { it !== toolbar }
                .first { visible(it) && it.isEnabled && it.isClickable }
            check(overflow.rootView === decor)
            IsolatedVisualDisplay.beforeLocalInput(home, decor)
            val local = Rect().also { check(overflow.getLocalVisibleRect(it)) }
            val position = IntArray(2).also(overflow::getLocationInWindow)
            val origin = IntArray(2).also(decor::getLocationInWindow)
            val x = position[0] - origin[0] + local.exactCenterX()
            val y = position[1] - origin[1] + local.exactCenterY()
            check(x >= 0 && x < decor.width && y >= 0 && y < decor.height)
            val screen = IntArray(2).also(decor::getLocationOnScreen)
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + screen[0], y + screen[1], 0)
                try {
                    event.offsetLocation(-screen[0].toFloat(), -screen[1].toFloat())
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    check(decor.dispatchTouchEvent(event))
                } finally { event.recycle() }
            }
        }
        val popup = await(c, onTimeout = { "Reader did not open its owned overflow window" }) {
            IsolatedVisualDisplay.checkActivity(home)
            val sameDisplay = WindowInspector.getGlobalWindowViews().filter {
                it.display?.displayId == home.display?.displayId && visible(it)
            }
            if (sameDisplay.size != 2 || decor !in sameDisplay) return@await null
            val root = sameDisplay.single { it !== decor }
            val params = root.layoutParams as? WindowManager.LayoutParams ?: return@await null
            if (root !is ViewGroup || root.context.packageName != home.packageName || !root.hasWindowFocus() ||
                root.rootView !== root || params.type != WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL ||
                params.token != decor.applicationWindowToken) return@await null
            var context = root.context
            val seenContexts = mutableSetOf<Context>()
            while (context is ContextWrapper && context !is Activity && seenContexts.add(context)) {
                context = context.baseContext
            }
            root.takeIf { context === home && toolbar.isOverflowMenuShowing }
        }
        try {
            fun verifyPopup() = await(c, onTimeout = {
                val details = c.onMain {
                    val params = popup.layoutParams as? WindowManager.LayoutParams
                    val owner = popup.isAttachedToWindow && popup.hasWindowFocus() && toolbar.isOverflowMenuShowing &&
                        popup.display?.displayId == home.display?.displayId && popup.rootView === popup &&
                        params?.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL &&
                        params.token == decor.applicationWindowToken && ownsSelectedReader()
                    if (!owner) return@onMain "ownerLost=true"
                    checkNotNull(IsolatedVisualDisplay.snapshot(home, popup))
                    val paragraphs = popup.descendants.filterIsInstance<ParagraphView>().toList()
                    val matches = paragraphs.filter { it.getText() == consentLabel }
                    val items = (0 until toolbar.menu.size()).map(toolbar.menu::getItem)
                    val viewports = popup.descendants.filterIsInstance<smallthingz.ui.scroll.NativeVerticalViewport>().toList()
                    fun geometry(view: View): String {
                        val xy = IntArray(2).also(view::getLocationInWindow)
                        val local = Rect()
                        val hasLocal = view.getLocalVisibleRect(local)
                        return "xy=${xy.contentToString()} size=${view.width}x${view.height} local=$hasLocal:${local.toShortString()}"
                    }
                    buildString {
                        append("modelMatches=${items.count { it.isVisible && it.isEnabled && it.title?.toString() == consentLabel }}")
                        append(" popup=${geometry(popup)} viewports=${viewports.size}")
                        for (viewport in viewports.take(2)) {
                            append(" viewport[${geometry(viewport)} scrollY=${viewport.state.value}")
                            append(" contentHeight=${viewport.getChildAt(0)?.height}]")
                        }
                        append(" paragraphs=${paragraphs.size} visibleParagraphs=${paragraphs.count { visible(it) }}")
                        append(" matchingLabels=${matches.size}")
                        for (label in matches.take(3)) {
                            append(" label[index=${paragraphs.indexOf(label)} ${geometry(label)} shown=${visible(label)}]")
                            val row = label.parent as? View
                            if (row == null) {
                                append(" rowMissing=true")
                                continue
                            }
                            append(" row[${geometry(row)} shown=${visible(row)} enabled=${row.isEnabled}")
                            append(" clickable=${row.isClickable} focusable=${row.isFocusable}]")
                            val node = row.createAccessibilityNodeInfo()
                            if (node == null) {
                                append(" nodeMissing=true")
                                continue
                            }
                            try {
                                append(" node[visible=${node.isVisibleToUser} enabled=${node.isEnabled}")
                                append(" clickable=${node.isClickable} actionClick=")
                                append(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
                                append("]")
                            } finally {
                                @Suppress("DEPRECATION")
                                node.recycle()
                            }
                        }
                    }
                }
                "Owned overflow did not show the full enabled image consent label: $details"
            }) {
                val params = popup.layoutParams as? WindowManager.LayoutParams ?: return@await null
                check(popup.hasWindowFocus() && toolbar.isOverflowMenuShowing &&
                    params.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL &&
                    params.token == decor.applicationWindowToken && popup.display?.displayId == home.display?.displayId)
                check(ownsSelectedReader())
                checkNotNull(IsolatedVisualDisplay.snapshot(home, popup))
                val label = popup.descendants.filterIsInstance<ParagraphView>().singleOrNull {
                    val bounds = Rect()
                    it.getText() == consentLabel && visible(it) && it.getLocalVisibleRect(bounds) &&
                        bounds == Rect(0, 0, it.width, it.height)
                } ?: return@await null
                val row = label.parent as? View ?: return@await null
                val node = row.createAccessibilityNodeInfo() ?: return@await null
                try {
                    true.takeIf { visible(row) && row.isEnabled && row.isClickable && row.isFocusable &&
                        node.isVisibleToUser && node.isEnabled && node.isClickable &&
                        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } }
                } finally {
                    @Suppress("DEPRECATION")
                    node.recycle()
                }
            }
            if (capturePopup == null) {
                verifyPopup()
            } else {
                fun requireOwner() {
                    val params = popup.layoutParams as? WindowManager.LayoutParams
                    check(popup.hasWindowFocus() && toolbar.isOverflowMenuShowing && popup.rootView === popup &&
                        popup.display?.displayId == home.display?.displayId &&
                        params?.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL &&
                        params.token == decor.applicationWindowToken && ownsSelectedReader())
                    checkNotNull(IsolatedVisualDisplay.snapshot(home, popup))
                }
                checkViewportClipControls()
                fun isUntransformed(view: View): Boolean = generateSequence(view) { it.parent as? View }
                    .all { it.matrix.isIdentity && it.alpha == 1f }
                val target = await(c, onTimeout = { "No settled owned consent label and scroll viewport" }) {
                    requireOwner()
                    val label = popup.descendants.filterIsInstance<ParagraphView>()
                        .singleOrNull { it.getText() == consentLabel && it.isShown && it.isLaidOut } ?: return@await null
                    val viewport = generateSequence(label.parent as? View) { it.parent as? View }
                        .filterIsInstance<smallthingz.ui.scroll.NativeVerticalViewport>().singleOrNull() ?: return@await null
                    (label to viewport).takeIf {
                        viewport.isLaidOut && viewport.state.viewportSize > 0 && isUntransformed(label)
                    }
                }
                val (label, viewport) = target
                fun bounds(view: View): Rect {
                    val xy = IntArray(2).also(view::getLocationInWindow)
                    return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
                }
                fun observation(): org.json.JSONObject {
                    requireOwner()
                    check(isUntransformed(label) && label.rootView === popup && viewport.rootView === popup &&
                        popup.descendants.filterIsInstance<ParagraphView>().singleOrNull { it.getText() == consentLabel } === label)
                    val row = label.parent as View
                    check(generateSequence(row) { it.parent as? View }.any { it === viewport })
                    val lr = bounds(label)
                    val rr = bounds(row)
                    val vr = bounds(viewport)
                    val labelClip = viewportClip(lr, vr, label)
                    val rowClip = viewportClip(rr, vr, row)
                    val fullLabel = labelClip.drawn == lr && labelClip.expected == lr
                    val fullRow = rowClip.drawn == rr && rowClip.expected == rr
                    val node = checkNotNull(row.createAccessibilityNodeInfo())
                    try {
                        check(label.isShown && row.isShown && row.isEnabled && row.isClickable && row.isFocusable &&
                            node.isEnabled && node.isClickable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
                        check(rr.contains(lr) && rr.left >= vr.left && rr.right <= vr.right && rr.height() <= vr.height())
                        val viewportLocal = Rect()
                        check(viewport.getLocalVisibleRect(viewportLocal) &&
                            viewportLocal == Rect(0, 0, viewport.width, viewport.height))
                        check(labelClip.drawn == labelClip.expected && rowClip.drawn == rowClip.expected) {
                            "Drawn consent bounds differ at scroll=${viewport.state.value} viewport=$vr " +
                                "label=$lr $labelClip row=$rr $rowClip"
                        }
                        return org.json.JSONObject().put("label", lr.toShortString()).put("row", rr.toShortString())
                            .put("viewport", vr.toShortString()).put("position", viewport.state.value)
                            .put("labelFullyVisible", fullLabel).put("rowFullyVisible", fullRow)
                            .put("nodeVisible", node.isVisibleToUser).put("rowBelow", rr.bottom > vr.bottom)
                            .put("labelBelow", lr.bottom > vr.bottom)
                    } finally {
                        @Suppress("DEPRECATION")
                        node.recycle()
                    }
                }
                val initial = c.onMain { observation() }
                var current = initial
                val positions = org.json.JSONArray().put(initial.getInt("position"))
                var steps = 0
                while (!current.getBoolean("rowFullyVisible") || !current.getBoolean("labelFullyVisible")) {
                    check(steps < 8) { "Owned consent row remained clipped after $steps forward scrolls: $current" }
                    val before = current.getInt("position")
                    c.onMain {
                        val fresh = observation()
                        check(fresh.toString() == current.toString() && !fresh.getBoolean("rowFullyVisible") &&
                            fresh.getBoolean("rowBelow") &&
                            !viewport.state.isScrollInProgress && viewport.canScrollVertically(1)) {
                            "Consent clipping cannot be reached by forward scroll: $fresh"
                        }
                        val node = checkNotNull(viewport.createAccessibilityNodeInfo())
                        try {
                            check(node.isScrollable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD })
                        } finally {
                            @Suppress("DEPRECATION")
                            node.recycle()
                        }
                        IsolatedVisualDisplay.beforeLocalInput(home, popup)
                        check(viewport.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                    }
                    current = await(c, onTimeout = { "Owned viewport did not complete forward scroll from $before" }) {
                        requireOwner()
                        if (viewport.state.value <= before || viewport.state.isScrollInProgress) return@await null
                        observation()
                    }
                    positions.put(current.getInt("position"))
                    steps++
                }
                verifyPopup()
                val settled = c.onMain { observation() }
                check(settled.getBoolean("nodeVisible") && settled.getBoolean("labelFullyVisible") && settled.getBoolean("rowFullyVisible"))
                check(steps != 0 || initial.toString() == settled.toString())
                val reach = org.json.JSONObject().put("initial", initial).put("final", settled)
                    .put("scrollSteps", steps).put("positions", positions)
                capturePopup(popup, reach)
                verifyPopup()
                check(c.onMain { observation().toString() } == settled.toString())
            }
        } catch (failure: Exception) {
            if (failureCaptureId != null && capturePopup != null) {
                try {
                    fun ownedSnapshot() = c.onMain {
                        val params = popup.layoutParams as? WindowManager.LayoutParams
                        check(popup.isAttachedToWindow && popup.rootView === popup && popup.hasWindowFocus() &&
                            toolbar.isOverflowMenuShowing && popup.display?.displayId == home.display?.displayId &&
                            params?.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL &&
                            params.token == decor.applicationWindowToken && ownsSelectedReader())
                        org.json.JSONObject(checkNotNull(IsolatedVisualDisplay.snapshot(home, popup)))
                    }
                    val before = ownedSnapshot()
                    val png = c.captureViewWindow(home, popup, failureCaptureId)
                    val after = ownedSnapshot()
                    for (key in listOf("nonce", "displayId", "windowId", "windowToken", "decorX", "decorY", "decorWidth", "decorHeight")) {
                        check(before.get(key) == after.get(key))
                    }
                    ins.sendStatus(0, Bundle().apply {
                        putString("compactReaderFallbackFailurePopup", after.put("capture", png.name)
                            .put("popupOwner", "neighbor").put("reason", failure.message?.take(1800)).toString())
                    })
                } catch (captureFailure: Exception) {
                    failure.addSuppressed(captureFailure)
                }
            }
            throw failure
        } finally {
            c.onMain {
                if (popup.isAttachedToWindow) {
                    IsolatedVisualDisplay.beforeLocalInput(home, popup)
                    val down = SystemClock.uptimeMillis()
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        check(popup.dispatchKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0)))
                    }
                }
            }
        }
        await(c, onTimeout = { "Overflow did not close back to the same blocked reader" }) {
            true.takeIf { !popup.isAttachedToWindow && decor.hasWindowFocus() && !toolbar.isOverflowMenuShowing && ownsSelectedReader() }
        }
    }

    private fun readerGeometry(page: ViewGroup, body: View): ReaderGeometry {
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
            page.offsetDescendantRectToMyCoords(view, it)
        }
        val bodyBounds = bounds(body)
        return ReaderGeometry(
            header = bounds(page.findViewById(R.id.header_container)),
            subject = bounds(page.findViewById(R.id.subject)),
            participants = bounds(page.findViewById(R.id.participants_container)),
            bodyLeft = bodyBounds.left,
            bodyTop = bodyBounds.top,
            bodyWidth = bodyBounds.width(),
        )
    }

    private fun readerUrlObservation(web: MessageWebView): String {
        fun kind(url: String?): String = when {
            url == null -> "none"
            url == "about:blank" -> "blank"
            url.startsWith(READER_DOCUMENT_TOKEN) -> "reader-token"
            url == PASSIVE_INLINE_SENTINEL -> "inline-sentinel"
            url.equals("data:text/html,%3C!--reader-warm--%3E", ignoreCase = true) -> "pool-warm"
            url.startsWith("data:text/html,%3C!--email-reset-", ignoreCase = true) -> "pool-reset"
            url.startsWith("data:", ignoreCase = true) -> "other-data"
            else -> "other"
        }
        val committed = web.committedReaderDocumentUrl
        return "urlKind=${kind(web.url)} originalKind=${kind(web.originalUrl)} commitKind=${kind(committed)} " +
            "urlMatchesCommit=${committed != null && web.url == committed} " +
            "originalMatchesCommit=${committed != null && web.originalUrl == committed}"
    }

    private fun probeBodyText(
        c: WindowCapture,
        web: MessageWebView,
        marker: String,
        ownsDocument: () -> Boolean,
    ): Int {
        val done = CountDownLatch(1)
        var matches: Int? = null
        c.onMain {
            check(ownsDocument())
            web.setFindListener { _, count, finished ->
                if (finished) {
                    if (ownsDocument()) matches = count
                    done.countDown()
                }
            }
            web.findAllAsync(marker)
        }
        try {
            check(done.await(2, TimeUnit.SECONDS))
            return checkNotNull(matches)
        } finally {
            c.onMain {
                web.setFindListener(null)
                if (ownsDocument()) web.clearMatches()
            }
        }
    }

    private fun verifyBody(
        c: WindowCapture,
        home: MessageHomeActivity,
        page: View,
        marker: String,
        expectedWebView: MessageWebView? = null,
        excludedMarkers: List<String> = emptyList(),
    ): String {
        fun ownsWeb(view: MessageWebView) =
            generateSequence(view as View) { it.parent as? View }.any { it === page }

        val (web, document) = c.onMain {
            IsolatedVisualDisplay.checkActivity(home)
            val web = expectedWebView ?: checkNotNull(page.findViewById<MessageWebView>(R.id.message_content))
            check(ownsWeb(web))
            val document = checkNotNull(web.committedReaderDocumentUrl)
            check(web.url == document && document.startsWith("about:blank?email-reader="))
            web to document
        }
        fun find(text: String): Int {
            val done = CountDownLatch(1)
            var matches = 0
            c.onMain {
                check(ownsWeb(web) && web.committedReaderDocumentUrl == document)
                web.setFindListener { _, count, finished ->
                    if (finished) { matches = count; done.countDown() }
                }
                web.findAllAsync(text)
            }
            try {
                check(done.await(5, TimeUnit.SECONDS))
                return matches
            } finally {
                c.onMain { web.setFindListener(null); web.clearMatches() }
            }
        }
        check(find(marker) > 0) { "Expected body marker missing: $marker" }
        excludedMarkers.forEach { check(find(it) == 0) { "Unexpected body marker: $it" } }
        c.onMain {
            IsolatedVisualDisplay.checkActivity(home)
            check(home.window.decorView.hasWindowFocus() && visible(web) && web.url == document &&
                web.committedReaderDocumentUrl == document && ownsWeb(web))
        }
        return document
    }

    /** Fixture-local and bounded. Never evict a blocked receipt and later admit the same token. */
    private class PassiveDocumentReceipts<T : Any> {
        private val renderers = IdentityHashMap<T, MutableMap<String, IntArray>>()
        private var documents = 0
        var overflow = false
            private set

        fun observe(renderer: T, phase: String) {
            if (!phase.startsWith(PASSIVE_DOCUMENT_RECEIPT_PREFIX) || overflow) return
            val payload = phase.removePrefix(PASSIVE_DOCUMENT_RECEIPT_PREFIX)
            val kind = PASSIVE_FRAME_KINDS.indexOf(payload.substringBefore('|'))
            val token = payload.substringAfter('|', missingDelimiterValue = "")
            if (kind < 0 || !token.startsWith(READER_DOCUMENT_TOKEN) ||
                (token.removePrefix(READER_DOCUMENT_TOKEN).toLongOrNull() ?: 0L) <= 0L
            ) return
            val perRenderer = renderers[renderer]
            val existing = perRenderer?.get(token)
            val counts = if (existing != null) existing else {
                if (documents >= PASSIVE_DOCUMENT_CAP) {
                    overflow = true
                    return
                }
                documents++
                renderers.getOrPut(renderer) { mutableMapOf() }.getOrPut(token) { IntArray(PASSIVE_FRAME_KINDS.size) }
            }
            if (counts[kind] <= PASSIVE_TRACE_CAP) counts[kind]++
        }

        class Receipt<T>(val renderer: T, val token: String, val counts: IntArray)

        fun snapshot(): List<Receipt<T>> = renderers.flatMap { (renderer, tokens) ->
            tokens.map { (token, counts) -> Receipt(renderer, token, counts.copyOf()) }
        }

        fun requireRetained(before: List<Receipt<T>>) {
            check(before.all { receipt ->
                val current = counts(receipt.renderer, receipt.token) ?: return@all false
                receipt.counts.indices.all { current[it] >= receipt.counts[it] }
            }) { "DOWN dropped a prior exact passive-document receipt" }
        }

        private fun counts(renderer: T, token: String?): IntArray? =
            token?.let { renderers[renderer]?.get(it) }

        fun count(renderer: T, token: String?, kind: String) =
            counts(renderer, token)?.get(PASSIVE_FRAME_KINDS.indexOf(kind)) ?: 0

        fun blocked(renderer: T, token: String?): Int {
            val current = counts(renderer, token) ?: return 0
            return (1 until current.size).sumOf { current[it] }
        }

        fun owns(
            renderer: T,
            document: String,
            publicUrl: String?,
            originalUrl: String?,
            requiresInlineReceipt: Boolean,
            allowsInlineSentinel: Boolean,
        ): Boolean {
            if (overflow || blocked(renderer, document) != 0) return false
            val served = count(renderer, document, "served-inline") in 1..PASSIVE_TRACE_CAP
            if (requiresInlineReceipt && !served) return false
            return publicUrl == document || (allowsInlineSentinel && served &&
                publicUrl == PASSIVE_INLINE_SENTINEL && originalUrl == document)
        }
    }

    private companion object {
        const val READER_DOCUMENT_TOKEN = "about:blank?email-reader="
        const val PASSIVE_INLINE_SENTINEL = "data:text/html;charset=utf-8;base64,"
        const val PASSIVE_TRACE_CAP = 8
        const val PASSIVE_DOCUMENT_CAP = 24
        const val PASSIVE_DOCUMENT_RECEIPT_PREFIX = "qa-passive-document-"
        val PASSIVE_FRAME_KINDS = listOf("served-inline", "empty-inline", "expected", "other-local", "remote", "other")
    }

    private fun visible(view: View?) = view != null && view.isShown && view.isAttachedToWindow && view.getGlobalVisibleRect(Rect())

    private fun <T : Any> await(
        c: WindowCapture,
        onTimeout: () -> String = { "Compact reader fixture condition did not settle" },
        read: () -> T?,
    ): T {
        val end = SystemClock.uptimeMillis() + 10_000
        do {
            c.onMain(read)?.let { return it }
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < end)
        error(onTimeout())
    }
}
