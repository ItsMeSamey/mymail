package app.smallthings.email.legacy.activity

import android.os.Build
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewStub
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.core.view.isVisible
import app.smallthings.email.android.R
import app.smallthings.email.backend.ComposerNavigation
import app.smallthings.email.compat.core.android.common.camera.CameraCaptureHandler
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.listener.RecipientExpanderListener
import app.smallthings.email.legacy.helper.SimpleTextWatcher
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.ui.compose.NativeComposerIdentityDropdown
import app.smallthings.email.legacy.ui.compose.NativeComposerToolbar
import app.smallthings.email.legacy.ui.compose.WrapUriTextWatcher
import app.smallthings.email.legacy.view.NativeMessageBodyView
import java.util.function.BooleanSupplier

/** Owns composer views while the controller restores the account and draft. */
abstract class ComposerScreen : BaseActivity() {
    protected lateinit var composeContent: View
    protected lateinit var subjectView: EditText
    protected lateinit var messageContentView: EditText
    protected lateinit var attachmentsView: LinearLayout
    protected lateinit var signatureView: EditText
    private lateinit var signatureHtmlPreview: NativeMessageBodyView
    private val signaturePreview by lazy { DI.get<LegacyIdentitySignatureWebViewConfigurator>() }
    private var attachmentMenu: NativeMailMenu? = null

    @JvmField
    protected var identityDropdown: NativeComposerIdentityDropdown? = null

    protected fun inflateComposer() {
        setLayout(R.layout.message_compose)
        val stub = checkNotNull(findViewById<ViewStub>(R.id.message_compose_content))
        stub.layoutInflater = LayoutInflater.from(ContextThemeWrapper(this, themeManager.appThemeResourceId))
        composeContent = stub.inflate()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    protected fun bindEditors(
        incognito: Boolean,
        changed: Runnable,
        expanded: BooleanSupplier,
        focusEditor: Runnable,
    ): TextWatcher {
        val watcher = object : SimpleTextWatcher() {
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = changed.run()
        }
        subjectView = checkNotNull(findViewById<EditText>(R.id.subject))
        messageContentView = checkNotNull(findViewById<EditText>(R.id.message_content))
        attachmentsView = checkNotNull(findViewById<LinearLayout>(R.id.attachments))
        for (editor in listOf(subjectView, messageContentView)) {
            editor.getInputExtras(true)?.putBoolean("allowEmoji", true)
            editor.applyPrivacy(incognito)
            editor.addTextChangedListener(watcher)
            if (editor === messageContentView) editor.addTextChangedListener(WrapUriTextWatcher())
            editor.addTextChangedListener(RecipientExpanderListener({ expanded.asBoolean }, { focusEditor.run() }))
            editor.setOnFocusChangeListener { _, focused -> if (focused) focusEditor.run() }
        }
        return watcher
    }

    private fun EditText.applyPrivacy(incognito: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val flag = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            imeOptions = if (incognito) imeOptions or flag else imeOptions and flag.inv()
        }
    }

    protected fun selectSignature(beforeQuote: Boolean, incognito: Boolean) {
        val upper = checkNotNull(findViewById<EditText>(R.id.upper_signature))
        val lower = checkNotNull(findViewById<EditText>(R.id.lower_signature))
        val upperPreview = checkNotNull(findViewById<NativeMessageBodyView>(R.id.upper_signature_html_preview))
        val lowerPreview = checkNotNull(findViewById<NativeMessageBodyView>(R.id.lower_signature_html_preview))
        signatureView = if (beforeQuote) upper else lower
        signatureHtmlPreview = if (beforeQuote) upperPreview else lowerPreview
        signatureView.applyPrivacy(incognito)
        (if (beforeQuote) lower else upper).isVisible = false
        (if (beforeQuote) lowerPreview else upperPreview).isVisible = false
    }

    protected fun displaySignature(plan: Int, text: String?) {
        val enabled = plan and ComposerNavigation.USE_SIGNATURE != 0
        val preview = enabled && (plan and ComposerNavigation.PREVIEW_SIGNATURE) != 0
        // Hidden raw text is still the outgoing value. Disabling it must not fire a draft edit.
        if (enabled) signatureView.setText(text)
        signatureView.isVisible = enabled && !preview
        if (preview) {
            val config = signaturePreview.buildWebConfig()
            signatureHtmlPreview.configure(config)
            signatureHtmlPreview.displaySignature(signaturePreview.buildSignatureHtmlPreviewText(text.orEmpty(), config))
        }
        signatureHtmlPreview.isVisible = preview
    }

    protected fun showAttachments(camera: CameraCaptureHandler, attach: Runnable) {
        val anchor = findViewById<View>(R.id.add_attachment) ?: findViewById<View>(R.id.toolbar) ?: return
        val popup = PopupMenu(this, anchor)
        popup.inflate(R.menu.message_attachment_option)
        popup.menu.findItem(R.id.open_camera).isVisible = camera.canLaunchCamera(this)
        popup.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.open_camera -> {
                    if (camera.hasCameraPermission(this)) camera.openCamera(this)
                    else camera.requestCameraPermission(this)
                }
                R.id.attach_file -> attach.run()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        attachmentMenu?.close()
        attachmentMenu = NativeMailMenu(anchor, popup.menu).also { it.show() }
    }

    protected abstract fun hasComposerMenu(): Boolean
    protected abstract fun prepareComposerMenu(menu: Menu)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        if (isFinishing || isDestroyed || !hasComposerMenu()) return false
        menuInflater.inflate(R.menu.message_compose_option, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        if (isFinishing || isDestroyed || !hasComposerMenu()) return false
        super.onPrepareOptionsMenu(menu)
        prepareComposerMenu(menu)
        findViewById<NativeComposerToolbar>(R.id.toolbar)?.bindMenu(menu)
        attachmentMenu?.rebind()
        return true
    }

    protected fun cancelComposerUiInput() {
        identityDropdown?.dismiss()
        attachmentMenu?.close()
        attachmentMenu = null
        findViewById<NativeComposerToolbar>(R.id.toolbar)?.cancelPendingNativeInput()
    }

    override fun onDestroy() {
        cancelComposerUiInput()
        identityDropdown?.close()
        findViewById<NativeComposerToolbar>(R.id.toolbar)?.close()
        super.onDestroy()
    }
}
