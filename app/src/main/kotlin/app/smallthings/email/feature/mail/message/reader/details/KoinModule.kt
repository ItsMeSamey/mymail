package app.smallthings.email.legacy.ui.messagedetails

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.R as AppCompatR
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.nativeui.mailTextMetrics
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.MessageDate
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus
import app.smallthings.email.legacy.view.readerActionBackground
import kotlin.math.roundToInt
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.settingsGroupBackground

val messageDetailsUiModule = module {
    viewModel {
        MessageDetailsViewModel(
            resources = get(),
            messageRepository = get(),
            folderQueryRepository = get(),
            messageListPreferencesManager = get(),
            contactRepository = get(),
            clipboardManager = get(),
            accountManager = get(),
            participantFormatter = get(),
            folderNameFormatter = get(),
        )
    }
    factory { AddToContactsLauncher() }
    factory { ShowContactLauncher() }
    factory {
        createMessageDetailsParticipantFormatter(
            contactNameProvider = get(),
            resources = get(),
            messageListPreferencesManager = get(),
        )
    }
}

internal class AddToContactsLauncher {
    fun launch(context: Context, name: String?, email: String): Boolean {
        val intent = Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
            type = ContactsContract.Contacts.CONTENT_ITEM_TYPE

            putExtra(ContactsContract.Intents.Insert.EMAIL, email)

            if (name != null) {
                putExtra(ContactsContract.Intents.Insert.NAME, name)
            }

            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT
        }

        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** The retained RecyclerView owns recycling and scrolling inside the bounded native window. */
internal class MessageDetailsSheet(
    private val activity: Activity,
    onDismiss: () -> Unit,
    entryEdge: NativeSheetEdge = NativeSheetEdge.BOTTOM,
) : AutoCloseable {
    private var closed = false
    val content: View = LayoutInflater.from(activity).inflate(R.layout.message_bottom_sheet, null, false)
    val recyclerView: RecyclerView = content.findViewById(R.id.message_details_list)
    private val light = AppCompatR.attr.isLightTheme
    private var dark = NativeSurfaceMaterial.isDark(activity, light)
    private fun color(role: Int) = NativeSurfaceMaterial.color(activity, dark, role)
    private val window = PortableDialogWindow(
        activity, activity.window, activity.getString(R.string.message_details_toolbar_title), "", "", null, light,
        edge = entryEdge, takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots.withScrollingBody(content, recyclerView, onEnvironmentChanged = ::bindContent),
    ) { if (!closed) onDismiss() }
    val dialog get() = window.dialog
    private val childListener = object : RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) = bindRow(view)
        override fun onChildViewDetachedFromWindow(view: View) = Unit
    }

    init {
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        recyclerView.addOnChildAttachStateChangeListener(childListener)
    }

    fun rebindEnvironment() = window.rebindEnvironment()
    fun setOwnerResumed(resumed: Boolean) = window.setOwnerResumed(resumed)
    fun acceptsContentAction() = !closed && window.acceptsContentAction()

    private fun bindContent() {
        if (closed) return
        dark = NativeSurfaceMaterial.isDark(activity, light)
        content.background = settingsGroupBackground(activity, light)
        content.clipToOutline = true
        content.findViewById<NativeIndeterminateProgressView>(R.id.message_details_progress)
            .setProgressColor(color(NativeSurfaceMaterial.FILLED_FILL))
        bindRow(content.findViewById(R.id.message_details_error))
        for (index in 0 until recyclerView.childCount) bindRow(recyclerView.getChildAt(index))
    }

    private fun bindRow(view: View) {
        if (closed) return
        when (view) {
            is TextView -> {
                val heading = view.id == R.id.title || view.id == R.id.extra
                val size = when (view.id) {
                    R.id.name -> 16f
                    R.id.title, R.id.extra, R.id.date, R.id.crypto_status_description -> 12f
                    else -> 14f
                }
                val height = when (size) { 16f -> 24f; 14f -> 20f; else -> 16f }
                val metrics = mailTextMetrics(activity, size, height)
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
                view.typeface = if (Build.VERSION.SDK_INT >= 28) {
                    Typeface.create(view.typeface, if (heading) 500 else 400, false)
                } else {
                    Typeface.create(view.typeface, Typeface.NORMAL)
                }
                view.letterSpacing = if (heading) 0.5f / size else 0f
                TextViewCompat.setLineHeight(view, metrics.lineHeightPx.roundToInt())
                val muted = when (view.id) {
                    R.id.email, R.id.date, R.id.extra, R.id.crypto_status_description -> true
                    else -> false
                }
                view.setTextColor(color(if (muted) NativeSurfaceMaterial.MUTED_INK else NativeSurfaceMaterial.NEUTRAL_INK))
            }
            is ImageView -> when (view.id) {
                R.id.menu_add_contact, R.id.menu_overflow -> {
                    view.imageTintList = ColorStateList.valueOf(color(NativeSurfaceMaterial.NEUTRAL_INK))
                    val start = view.paddingStart
                    val end = view.paddingEnd
                    val top = view.paddingTop
                    val bottom = view.paddingBottom
                    view.background = activity.readerActionBackground(color(NativeSurfaceMaterial.FILLED_FILL))
                    view.setPaddingRelative(start, top, end, bottom)
                }
                R.id.folder_icon -> view.imageTintList = ColorStateList.valueOf(color(NativeSurfaceMaterial.NEUTRAL_INK))
            }
            is ViewGroup -> for (index in 0 until view.childCount) bindRow(view.getChildAt(index))
            else -> if (view.javaClass == View::class.java) {
                val fill = color(NativeSurfaceMaterial.DIVIDER)
                val retained = view.background as? NativeWindowBackdrop
                if (retained == null) view.background = NativeWindowBackdrop.foreground(fill, dark) else retained.bind(fill, dark)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        recyclerView.removeOnChildAttachStateChangeListener(childListener)
        recyclerView.adapter = null
        window.close()
    }
}

data class MessageDetailsUi(
    val date: MessageDate,
    val cryptoDetails: CryptoDetails?,
    val from: List<Participant>,
    val sender: List<Participant>,
    val replyTo: List<Participant>,
    val to: List<Participant>,
    val cc: List<Participant>,
    val bcc: List<Participant>,
    val folder: FolderInfoUi?,
)

data class CryptoDetails(
    val cryptoStatus: MessageCryptoDisplayStatus,
    val isClickable: Boolean,
)

data class Participant(
    val displayName: CharSequence?,
    val emailAddress: String,
    val contactLookupUri: Uri?,
) {
    val isInContacts: Boolean
        get() = contactLookupUri != null

    val address: Address
        get() = Address(emailAddress, displayName?.toString())
}

data class FolderInfoUi(
    val displayName: String,
    val type: FolderType,
)

internal class ShowContactLauncher {
    fun launch(context: Context, contactLookupUri: Uri): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = contactLookupUri
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT
        }

        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
