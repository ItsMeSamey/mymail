package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import android.graphics.Typeface
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.compat.feature.account.common.ui.AccountFrameClock
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial

internal class CertificateContent(context: Context, clock: AccountFrameClock) : LinearLayout(context), AutoCloseable {
    private data class Row(val text: NativeRichTextView, val detail: Boolean)
    private val rows = linkedMapOf<String, Row>()
    private val overview = LinearLayout(context).apply { orientation = VERTICAL }
    private val details = LinearLayout(context).apply { orientation = VERTICAL }
    private val detailsMotion = CertificateDetailsMotion(context, clock, details)

    init {
        orientation = VERTICAL
        addView(overview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(detailsMotion, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(state: State) {
        val ink = NativeSemanticPalette.resolve(context, NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)).onSurface
        val used = mutableSetOf<String>()
        var detailSection = false
        fun text(key: String, value: String, style: Int = R.style.TextAppearance_Email_BodyMedium,
            heading: Boolean = false, mono: Boolean = false) {
            used += key
            val detail = detailSection
            val container = if (detail) details else overview
            val row = rows.getOrPut(key) {
                val label = NativeRichTextView(context).apply {
                    isAccessibilityHeading = heading
                    setTextAppearance(style)
                    if (mono) typeface = Typeface.MONOSPACE
                }
                container.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (container.childCount > 0 || detail) topMargin = (8 * resources.displayMetrics.density).toInt()
                })
                Row(label, detail)
            }
            row.text.setTextColor(ink)
            row.text.text = value
            row.text.visibility = VISIBLE
        }
        text("subtitle", context.getString(R.string.account_server_certificate_unknown_error_subtitle),
            R.style.TextAppearance_Email_TitleMedium, heading = true)
        if (state.hasCertificateSaveError) {
            text("save-error", context.getString(R.string.account_server_certificate_trust_write_failed))
        }
        state.certificateError?.let { error ->
            text("description", context.getString(R.string.account_server_certificate_unknown_error_description_format,
                DefaultServerNameFormatter().format(error.hostname)))
            if (state.isShowServerCertificate || details.childCount > 0) {
                detailSection = true
                text("details", context.getString(R.string.account_server_certificate_section_title),
                    R.style.TextAppearance_Email_TitleMedium, heading = true)
                with(error.serverCertificateProperties) {
                    if (subjectAlternativeNames.isNotEmpty()) {
                        text("sans-title", context.getString(R.string.account_server_certificate_subject_alternative_names),
                            R.style.TextAppearance_Email_LabelLarge, heading = true)
                        subjectAlternativeNames.forEachIndexed { index, name ->
                            text("san-$index", "• " + DefaultServerNameFormatter().format(name))
                        }
                    }
                    fun item(key: String, title: Int, value: String) {
                        text("$key-title", context.getString(title), R.style.TextAppearance_Email_LabelLarge, heading = true)
                        text(key, value)
                    }
                    item("not-before", R.string.account_server_certificate_not_valid_before, notValidBefore)
                    item("not-after", R.string.account_server_certificate_not_valid_after, notValidAfter)
                    item("subject", R.string.account_server_certificate_subject, subject)
                    item("issuer", R.string.account_server_certificate_issuer, issuer)
                    text("fingerprints", context.getString(R.string.account_server_certificate_fingerprints_section),
                        R.style.TextAppearance_Email_TitleSmall, heading = true)
                    val formatter = DefaultFingerprintFormatter()
                    listOf("SHA-1" to fingerprintSha1, "SHA-256" to fingerprintSha256, "SHA-512" to fingerprintSha512).forEach {
                        text(it.first + "-title", it.first, R.style.TextAppearance_Email_LabelLarge, heading = true)
                        text(it.first, formatter.format(it.second), R.style.TextAppearance_Email_BodySmall, mono = true)
                    }
                }
            }
        }
        rows.forEach { (key, row) ->
            // Keep an exiting certificate painted if its source state is being cleared.
            if (key !in used && (!row.detail || state.certificateError != null)) row.text.visibility = View.GONE
        }
        used.forEach { key ->
            val row = checkNotNull(rows[key])
            (if (row.detail) details else overview).bringChildToFront(row.text)
        }
        detailsMotion.bind(state.isShowServerCertificate && state.certificateError != null)
    }

    override fun close() {
        detailsMotion.close()
        rows.clear()
    }
}
