package app.smallthings.email.feature.mail.message.reader.api.ui.component.organism

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import app.smallthings.email.feature.mail.message.reader.api.R
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeButtonTouchTarget
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlin.math.roundToInt

/** Retained native attachment card with independent open/download actions. */
fun <TPart> AttachmentCard(
    context: Context,
    attachment: AttachmentUiItem<TPart>,
    onClick: () -> Unit,
    onDownloadClick: () -> Unit,
): View {
    var ui = context.reverbUiEnvironment()
    val palette = ui.colors.settingsControls
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (density * value).roundToInt()
    val title = when {
        attachment.filename == null -> context.getString(R.string.unnamed_attachment_title)
        attachment.encrypted && !attachment.isUnavailable -> context.getString(R.string.encrypted_attachment_title)
        else -> requireNotNull(attachment.filename)
    }
    val groupRecipe = ui.appearance.groupSurfaces.settingsGroup
    val card = groupRecipe.create(context).apply {
        groupRecipe.bind(this, ui.colors)
        if (!attachment.isUnavailable) setOnClickListener { onClick() }
    }
    val owner = ReaderAttachmentOwner(context)
    owner.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val imageSource = when (attachment) {
        is AttachmentUiItem.RemoteImage -> attachment.url
        is AttachmentUiItem.InlinedImage -> if (attachment.rawBase64.startsWith("data:", ignoreCase = true)) {
            attachment.rawBase64
        } else {
            "data:image/png;base64," + attachment.rawBase64
        }
        is AttachmentUiItem.File, is AttachmentUiItem.InlinedFile, is AttachmentUiItem.Unavailable -> null
    }
    if (imageSource != null) {
        val preview = FrameLayout(context)
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = title
            setOnClickListener { onClick() }
        }
        val progress = NativeIndeterminateProgressView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        preview.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        preview.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.CENTER))
        image.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            private var requestManager: RequestManager? = null
            override fun onViewAttachedToWindow(view: View) {
                progress.visibility = View.VISIBLE
                val manager = Glide.with(image)
                requestManager = manager
                manager.load(imageSource).centerCrop().listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(
                        error: GlideException?,
                        model: Any?,
                        target: Target<Drawable>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        progress.visibility = View.GONE
                        return false
                    }

                    override fun onResourceReady(
                        resource: Drawable,
                        model: Any,
                        target: Target<Drawable>?,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        progress.visibility = View.GONE
                        return false
                    }
                }).into(image)
            }

            override fun onViewDetachedFromWindow(view: View) {
                requestManager?.clear(image)
                requestManager = null
            }
        })
        card.addRow(preview, NativeGroupLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(256)))
    }
    val isImage = attachment is AttachmentUiItem.InlinedImage || attachment is AttachmentUiItem.RemoteImage
    val download = if (attachment.isUnavailable) {
        null
    } else {
        val glyph = ImageView(context).apply {
            setImageResource(if (attachment.encrypted) R.drawable.reader_lock else R.drawable.reader_download)
        }
        NativeMaterialButtonView(
            context, ui.appearance.buttons.raisedIcon, ui.textDensity, ui.fontResolver, onClick = onDownloadClick,
        ).apply {
            contentDescription = context.getString(
                if (attachment.encrypted) R.string.encrypted_attachment_title else R.string.reader_download_attachment,
            )
            setLeadingView(glyph)
            bind("", true, ui.colors.buttonPalette)
        }
    }
    val row = NativeSettingsRow(context, palette, NativeSettingsRowStyle(containerFill = true)).apply {
        bind(
            title = title,
            detail = if (attachment.isUnavailable) {
                context.getString(R.string.reader_attachment_unavailable)
            } else {
                attachment.formattedSize
            },
            icon = ContextCompat.getDrawable(context, if (isImage) R.drawable.reader_image else R.drawable.reader_description),
            value = attachment.formattedSize.takeIf { attachment.isUnavailable },
            onClick = onClick.takeUnless { attachment.isUnavailable },
        )
        if (download != null) {
            setAccessory(NativeButtonTouchTarget(download)) { ink -> download.setLeadingImageTint(ink) }
        }
    }
    owner.repaint = {
        ui = context.reverbUiEnvironment()
        groupRecipe.bind(card, ui.colors)
        row.applyPalette(ui.colors.settingsControls)
        download?.bindTypography(ui.textDensity, ui.fontResolver)
        download?.bind("", true, ui.colors.buttonPalette)
    }
    if (download != null) owner.retire = download::close
    card.addRow(row, NativeGroupLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return owner
}


/** Rebinds paint without replacing attachment identity, image requests or accepted actions. */
private class ReaderAttachmentOwner(context: Context) : FrameLayout(context), AutoCloseable {
    var repaint: () -> Unit = {}
    var retire: () -> Unit = {}
    private var ownerLifecycle: Lifecycle? = null
    private var closed = false
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) close()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        val next = findViewTreeLifecycleOwner()?.lifecycle
        if (next !== ownerLifecycle) {
            ownerLifecycle?.removeObserver(observer)
            ownerLifecycle = next
            next?.addObserver(observer)
        }
        repaint()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        repaint()
    }

    override fun onDetachedFromWindow() {
        if (ownerLifecycle == null) close()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        ownerLifecycle?.removeObserver(observer)
        ownerLifecycle = null
        retire()
        repaint = {}
        retire = {}
    }
}
