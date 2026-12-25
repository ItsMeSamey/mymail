package app.smallthings.email.legacy.ui

import android.content.ActivityNotFoundException
import android.content.AsyncQueryHandler
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Intents
import android.provider.ContactsContract.QuickContact
import android.provider.ContactsContract.RawContacts
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.Toast
import app.smallthings.email.android.R
import app.smallthings.email.legacy.mail.Address

/** Square avatar host. Android clips attached GPU layers and the reusable path clips software captures. */
internal open class ContactAvatarClip(context: Context) : FrameLayout(context) {
    private val circle = Path()

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        circle.rewind()
        circle.addOval(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        invalidateOutline()
    }

    override fun draw(canvas: Canvas) {
        if (canvas.isHardwareAccelerated && isAttachedToWindow) {
            super.draw(canvas)
            return
        }
        val saved = canvas.save()
        try {
            canvas.clipPath(circle)
            super.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}

/**
 * ContactBadge replaces the android ContactBadge for custom drawing.
 *
 * Based on QuickContactBadge:
 * https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/widget/QuickContactBadge.java
 */
open class ContactBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : NativeContactAvatarView(context, attrs, defStyle), View.OnClickListener {
    private val queryHandler = QueryHandler(context.contentResolver)
    private var contactUri: Uri? = null
    private var contactEmail: String? = null
    private var extras: Bundle? = null
    private var pending: Lookup? = null

    private class Lookup(val email: String, val trigger: Boolean)

    init {
        setOnClickListener(this)
    }

    /** The caller binds the photo separately from the QuickContact target. */
    open fun assignContactUri(contactUri: Uri?) {
        pending = null
        this.contactUri = contactUri
        contactEmail = null
        extras = null
        isEnabled = contactUri != null
    }

    /** Look up the contact now or on activation, passing extras to the contact editor on a miss. */
    open fun assignContactFromEmail(emailAddress: String?, lazyLookup: Boolean, extras: Bundle?) {
        pending = null
        contactUri = null
        contactEmail = emailAddress
        this.extras = extras
        isEnabled = emailAddress != null
        if (!lazyLookup && emailAddress != null) lookup(emailAddress, trigger = false)
    }

    open fun setContact(address: Address) {
        val info = Bundle().apply { putString(Intents.Insert.NAME, address.personal) }
        assignContactFromEmail(address.address, lazyLookup = true, extras = info)
    }

    override fun onClick(view: View) {
        val uri = contactUri
        if (uri != null) showContact(uri) else contactEmail?.let { lookup(it, trigger = true) }
    }

    private fun showContact(uri: Uri) {
        QuickContact.showQuickContact(context, this, uri, QuickContact.MODE_LARGE, null)
    }

    private fun lookup(email: String, trigger: Boolean) {
        val request = Lookup(email, trigger)
        pending = request
        queryHandler.startQuery(
            EMAIL_LOOKUP, request, Uri.withAppendedPath(Email.CONTENT_LOOKUP_URI, Uri.encode(email)),
            EMAIL_LOOKUP_PROJECTION, null, null, null,
        )
    }

    override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        event.className = ContactBadge::class.java.name
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = ContactBadge::class.java.name
    }

    private inner class QueryHandler(resolver: ContentResolver) : AsyncQueryHandler(resolver) {
        override fun onQueryComplete(token: Int, cookie: Any?, cursor: Cursor?) {
            // A recycled recipient row may have another contact by the time this cursor arrives.
            val request = pending
            if (request == null || cookie !== request) {
                cursor?.close()
                return
            }
            val uri = cursor.use {
                if (it != null && it.moveToFirst()) Contacts.getLookupUri(it.getLong(0), it.getString(1)) else null
            }
            pending = null
            contactUri = uri
            isEnabled = uri != null || contactEmail != null
            if (!request.trigger) return
            if (uri != null) {
                showContact(uri)
                return
            }
            val intent = Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("mailto", request.email, null))
            extras?.let { intent.putExtras(it) }
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.error_activity_not_found, Toast.LENGTH_LONG).show()
            }
        }
    }

    private companion object {
        const val EMAIL_LOOKUP = 0
        val EMAIL_LOOKUP_PROJECTION = arrayOf(RawContacts.CONTACT_ID, Contacts.LOOKUP_KEY)
    }
}
