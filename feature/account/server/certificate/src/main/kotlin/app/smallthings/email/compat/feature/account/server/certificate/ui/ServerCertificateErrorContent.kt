package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import app.smallthings.email.compat.feature.account.server.certificate.R
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeActionSheetContentContext
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.font.FontFamily
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.text.view.NativeSourceAccessibilityNode

/** Retained certificate details; the sheet owns clipping, scrolling and accessibility. */
internal class CertificateContent(
    context: Context,
    private val window: NativeActionSheetContentContext,
) : LinearLayout(context), AutoCloseable {
    private data class Row(
        val text: ParagraphView,
        val role: NativeTypographyRole,
        val mono: Boolean,
        val lease: AutoCloseable,
        val detail: Boolean,
    )
    private val rows = linkedMapOf<String, Row>()
    private val overview = LinearLayout(context).apply { orientation = VERTICAL }
    private val details = LinearLayout(context).apply { orientation = VERTICAL }
    private val detailsMotion = CertificateDetailsMotion(context, window.runtime.scope, details)

    init {
        orientation = VERTICAL
        addView(overview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(detailsMotion, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(state: State) {
        val ui = context.reverbUiEnvironment()
        val used = mutableSetOf<String>()
        var detailSection = false
        fun text(key: String, value: String, role: NativeTypographyRole = NativeTypographyRole.BODY_MEDIUM,
            heading: Boolean = false, mono: Boolean = false) {
            used += key
            val detail = detailSection
            val container = if (detail) details else overview
            val style = ui.appearance.typography[role].let { if (mono) it.copy(fontFamily = FontFamily.Monospace) else it }
            val row = rows.getOrPut(key) {
                val label = ParagraphView(context, style, ui.textDensity, ui.fontResolver, ui.colors.onSurface).apply {
                    isAccessibilityHeading = heading
                }
                val lease = label.bindPlainTextAccessibility(window.accessibility.cursor, window.accessibility.geometry,
                    sourceNode = { if (!detail || detailsMotion.targetVisible) window.accessibility.sourceNode(label)
                        else NativeSourceAccessibilityNode.absent() }) {
                    (!detail || detailsMotion.targetVisible) && window.accessibility.sourceNode(label).present
                }
                container.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (container.childCount > 0 || detail) topMargin = (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).toInt()
                })
                Row(label, role, mono, lease, detail)
            }
            row.text.setTypography(style, ui.textDensity, ui.fontResolver)
            row.text.animateTextColor(ui.colors.onSurface)
            row.text.setText(value)
            row.text.visibility = VISIBLE
        }
        text("subtitle", context.getString(R.string.account_server_certificate_unknown_error_subtitle),
            NativeTypographyRole.TITLE_MEDIUM, heading = true)
        if (state.hasCertificateSaveError) {
            text("save-error", context.getString(R.string.account_server_certificate_trust_write_failed))
        }
        state.certificateError?.let { error ->
            text("description", context.getString(R.string.account_server_certificate_unknown_error_description_format,
                DefaultServerNameFormatter().format(error.hostname)))
            if (state.isShowServerCertificate || details.childCount > 0) {
                detailSection = true
                text("details", context.getString(R.string.account_server_certificate_section_title),
                    NativeTypographyRole.TITLE_MEDIUM, heading = true)
                with(error.serverCertificateProperties) {
                    if (subjectAlternativeNames.isNotEmpty()) {
                        text("sans-title", context.getString(R.string.account_server_certificate_subject_alternative_names),
                            NativeTypographyRole.LABEL_LARGE, heading = true)
                        subjectAlternativeNames.forEachIndexed { index, name ->
                            text("san-$index", "• " + DefaultServerNameFormatter().format(name))
                        }
                    }
                    fun item(key: String, title: Int, value: String) {
                        text("$key-title", context.getString(title), NativeTypographyRole.LABEL_LARGE, heading = true)
                        text(key, value)
                    }
                    item("not-before", R.string.account_server_certificate_not_valid_before, notValidBefore)
                    item("not-after", R.string.account_server_certificate_not_valid_after, notValidAfter)
                    item("subject", R.string.account_server_certificate_subject, subject)
                    item("issuer", R.string.account_server_certificate_issuer, issuer)
                    text("fingerprints", context.getString(R.string.account_server_certificate_fingerprints_section),
                        NativeTypographyRole.TITLE_SMALL, heading = true)
                    val formatter = DefaultFingerprintFormatter()
                    listOf("SHA-1" to fingerprintSha1, "SHA-256" to fingerprintSha256, "SHA-512" to fingerprintSha512).forEach {
                        text(it.first + "-title", it.first, NativeTypographyRole.LABEL_LARGE, heading = true)
                        text(it.first, formatter.format(it.second), NativeTypographyRole.BODY_SMALL, mono = true)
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
        rows.values.forEach { it.lease.close() }
        rows.clear()
    }
}
