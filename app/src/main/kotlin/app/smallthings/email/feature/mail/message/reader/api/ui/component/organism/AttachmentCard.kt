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
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.settingsGroupBackground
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
    val themeAttribute = AppCompatR.attr.isLightTheme
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (density * value).roundToInt()
    val title = when {
        attachment.filename == null -> context.getString(R.string.unnamed_attachment_title)
        attachment.encrypted && !attachment.isUnavailable -> context.getString(R.string.encrypted_attachment_title)
        else -> requireNotNull(attachment.filename)
    }
    val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = settingsGroupBackground(context, themeAttribute)
        clipToOutline = true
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
        card.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(256)))
    }
    val isImage = attachment is AttachmentUiItem.InlinedImage || attachment is AttachmentUiItem.RemoteImage
    val download = if (attachment.isUnavailable) {
        null
    } else {
        RaisedIconAction(
            context,
            requireNotNull(ContextCompat.getDrawable(context, if (attachment.encrypted) R.drawable.ic_lock else R.drawable.ic_download)),
            context.getString(if (attachment.encrypted) R.string.encrypted_attachment_title else R.string.reader_download_attachment),
            themeAttribute,
        ).apply { bindAction(true, onDownloadClick) }
    }
    val row = SettingsActionRow(context, themeAttribute).apply {
        setEdges(first = imageSource == null, last = true)
        val detail = if (attachment.isUnavailable) {
            context.getString(R.string.reader_attachment_unavailable)
        } else attachment.formattedSize
        bind(
            title, detail, ContextCompat.getDrawable(context, if (isImage) R.drawable.ic_image else R.drawable.ic_description),
            onClick.takeUnless { attachment.isUnavailable },
        )
        if (download != null) {
            setAccessory(download, FrameLayout.LayoutParams(dp(48), dp(48)))
        } else if (attachment.formattedSize.isNotBlank()) {
            val size = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL, themeAttribute)
            size.setLabel(attachment.formattedSize)
            setAccessory(size, FrameLayout.LayoutParams(-2, -2))
        }
    }
    owner.repaint = {
        card.background = settingsGroupBackground(context, themeAttribute)
        row.refreshMaterial()
        download?.bindInk(context.nativeSemanticPalette().onSurface)
    }
    card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return owner
}


/** Rebinds paint without replacing attachment identity, image requests or accepted actions. */
private class ReaderAttachmentOwner(context: Context) : FrameLayout(context), AutoCloseable {
    var repaint: () -> Unit = {}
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
        repaint = {}
    }
}
