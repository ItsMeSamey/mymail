package app.smallthings.email.android

import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import smallthingz.ui.common.ToggleRow
import smallthingz.ui.common.ToggleState
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.CredentialKeyboard
import android.widget.*
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.mail.MailComposerFields

internal class Composer(private val ui: MainActivity, private val draft: JSONObject) : DefaultLifecycleObserver {
    private enum class Login(val key: String, val label: String) {
        FROM("from", "From"), HOST("host", "SMTP server · TLS 465"),
        USER("user", "Username"), PASSWORD("password", "App password")
    }
    private val model = ui.model
    private val fields = MailComposerFields(ui, ui.controls, "Subject")
    private val subject = fields.subjectEditor
    private val body = EditText(ui).apply {
        hint = "Message"
        minLines = 4
        gravity = android.view.Gravity.TOP
        background = null
        setPadding(ui.dp(12), ui.dp(16), ui.dp(12), ui.dp(12))
        setTextColor(ui.palette.onSurface)
        setHintTextColor(ui.palette.onSurfaceVariant)
        isSaveEnabled = false
    }
    private val recipients = listOf("to" to "To", "cc" to "Cc", "bcc" to "Bcc", "replyTo" to "Reply to")
        .associate { (key, label) -> key to ui.field(label) }
    private var receipt = ToggleState("Read receipt", draft.optBoolean("receipt"), true)
    private val toggle = ToggleRow(ui, receipt, ui.controls) { checked -> bindReceipt(checked) }
    private fun bindReceipt(checked: Boolean, enabled: Boolean = true) {
        receipt = receipt.copy(checked = checked, enabled = enabled)
        toggle.bind(receipt, ui.controls)
    }
    private var popup: android.app.Dialog? = null
    private val attachments = draft.optJSONArray("attachments") ?: JSONArray()
    private val fileRows = ui.column()
    private val dialog = MaterialAlertDialogBuilder(ui).setTitle("New message").setPositiveButton("Send…", null)
        .setNegativeButton("Cancel", null).setNeutralButton("Attach", null).create()

    init {
        model.draft = draft
        ui.lifecycle.addObserver(this)
        val extra = recipients.filterKeys { it != "to" }
        val expanded = extra.keys.any { draft.label(it).isNotBlank() } || draft.optBoolean("expanded")
        for ((key, field) in recipients) {
            field.setText(draft.label(key))
            field.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            field.background = null
            field.setTextColor(ui.palette.onSurface)
            field.setHintTextColor(ui.palette.onSurfaceVariant)
            field.setPadding(ui.dp(12), 0, ui.dp(12), 0)
            field.minimumHeight = ui.dp(48)
            if (key != "to") {
                field.visibility = if (expanded) View.VISIBLE else View.GONE
                fields.addRecipientRow(field, LinearLayout.LayoutParams(-1, -2))
            } else {
                val line = LinearLayout(ui)
                line.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
                if (!expanded) line.addView(TextView(ui).apply {
                    text = "Cc / Bcc"
                    contentDescription = "Show Cc, Bcc and reply address"
                    setTextColor(ui.palette.primary)
                    gravity = android.view.Gravity.CENTER
                    minimumHeight = ui.dp(48)
                    setPadding(ui.dp(8), 0, ui.dp(12), 0)
                    setOnClickListener {
                        android.transition.TransitionManager.beginDelayedTransition(fields.view)
                        visibility = View.GONE
                        extra.values.forEach { it.visibility = View.VISIBLE }
                        extra.getValue("cc").requestFocus()
                    }
                })
                fields.addRecipientRow(line, LinearLayout.LayoutParams(-1, -2))
            }
        }
        subject.setText(draft.label("subject"))
        body.setText(draft.label("body"))
        showFiles()
        val column = ui.column().apply {
            setPadding(ui.dp(18), 0, ui.dp(18), 0)
            addView(fields.view)
            addView(body)
            addView(toggle.view)
            addView(fileRows)
        }
        dialog.setView(ScrollView(ui).apply { addView(column) })
        dialog.setCancelable(false)
        dialog.show()
        dialog.getButton(-1).setOnClickListener { confirm() }
        dialog.getButton(-2).setOnClickListener {
            if (body.text.isEmpty() && subject.text.isEmpty() &&
                    attachments.length() == 0 && recipients.values.all { it.text.isEmpty() }) close()
            else popup = MaterialAlertDialogBuilder(ui).setMessage("Discard this message?")
                .setNegativeButton("Keep editing", null).setPositiveButton("Discard") { _, _ -> close() }.show()
        }
        dialog.getButton(-3).setOnClickListener { ui.pickFile() }
        if (model.busy.value) enable(false)
    }

    private fun snapshot() = JSONObject().apply {
        for ((key, field) in recipients) put(key, field.text.toString())
        put("subject", subject.text.toString())
        put("body", body.text.toString())
        put("parent", draft.label("parent"))
        put("receipt", receipt.checked)
        put("expanded", recipients.getValue("cc").visibility == View.VISIBLE)
        put("attachments", attachments)
    }

    fun retain() { model.draft = snapshot() }

    private fun showFiles() {
        fileRows.removeAllViews()
        attachments.objects().forEachIndexed { index, file ->
            fileRows.addView(Button(ui).apply {
                text = "Remove " + file.getString("name")
                setOnClickListener { attachments.remove(index); showFiles() }
            })
        }
    }

    fun attach(uri: Uri) {
        if (attachments.length() >= 16) return failure("Attach up to 16 files")
        enable(false)
        ui.lifecycleScope.launch {
            val part = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = ui.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "attachment"
                    val limit = 12 * 1024 * 1024 - attachments.objects().sumOf { it.optInt("size") }
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use { source ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(32768)
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            require(n > 0 && output.size() + n <= limit)
                            output.write(buffer, 0, n)
                        }
                        output.toByteArray()
                    }
                    JSONObject().put("name", name).put("type", resolver.getType(uri).orEmpty())
                        .put("size", bytes.size).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                }.getOrNull()
            }
            enable()
            if (part == null) failure("Cannot attach file. Total limit is 12 MiB.")
            else { attachments.put(part); showFiles() }
        }
    }

    private fun confirm() {
        val signed = model.page.value.label("signedIn")
        val saved = model.outgoing()
        val builder = MaterialAlertDialogBuilder(ui).setTitle("Send message").setNegativeButton("Cancel", null)
        val login = saved ?: JSONObject()
        var group: CredentialFieldGroup<Login>? = null
        if (signed.isNotEmpty() || saved != null) {
            builder.setMessage("Send from " + signed.ifEmpty { saved?.label("from").orEmpty() } + "?")
        } else {
            val specs = Login.entries.map {
                CredentialFieldSpec(it, it.label, if (it == Login.PASSWORD) CredentialKeyboard.PASSWORD else CredentialKeyboard.TEXT)
            }
            val credentials = CredentialFieldGroup(ui, ui.controls, specs) { id, text -> login.put(id.key, text) }
            group = credentials
            credentials.bind(Login.entries.map { CredentialFieldState(it, "") })
            builder.setView(ScrollView(ui).apply {
                setPadding(ui.dp(20), 0, ui.dp(20), 0)
                addView(credentials.view)
            })
        }
        popup = builder.setOnDismissListener { group?.close() }.setPositiveButton("Send") { _, _ ->
            if (!model.busy.value) {
                enable(false)
                retain()
                model.send("submit", login, changes = model.draft)
            }
        }.show()
    }

    fun enable(enabled: Boolean = true) {
        fun bind(view: android.view.View) {
            view.isEnabled = enabled
            if (view is ViewGroup) for (i in 0 until view.childCount) bind(view.getChildAt(i))
        }
        dialog.window?.decorView?.let { bind(it) }
        bindReceipt(receipt.checked, enabled)
    }

    fun failure(message: String) {
        enable()
        popup = MaterialAlertDialogBuilder(ui).setMessage(message).setPositiveButton("OK", null).show()
    }

    fun close() {
        model.draft = null
        ui.editor = null
        release()
    }

    override fun onDestroy(owner: LifecycleOwner) = release()

    private fun release() {
        ui.lifecycle.removeObserver(this)
        popup?.dismiss()
        dialog.dismiss()
        toggle.close()
    }
}
