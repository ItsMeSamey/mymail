package app.smallthings.email.android.widget.provider

import app.smallthings.email.compat.feature.widget.message.list.BaseMessageListWidgetProvider
import app.smallthings.email.compat.feature.widget.unread.BaseUnreadWidgetProvider

/**
 * IMPORTANT: The fully qualified name for this class must be
 *            `app.smallthings.email.android.widget.provider.MessageListWidgetProvider`.
 *            Otherwise widgets created with older versions of the app using a different name
 *            will stop working or disappear.
 */
class MessageListWidgetProvider : BaseMessageListWidgetProvider()

/**
 * IMPORTANT: The fully qualified name for this class must be
 *            `app.smallthings.email.android.widget.provider.UnreadWidgetProvider`.
 *            Otherwise widgets created with older versions of the app using a different name
 *            will stop working or disappear.
 */
class UnreadWidgetProvider : BaseUnreadWidgetProvider()
