package app.smallthings.email.legacy.ui.messagelist

import androidx.annotation.Keep

/**
 * Restores FragmentManager entries saved before the list implementation was consolidated.
 * New navigation creates [LegacyMessageListFragment] directly.
 */
@Keep
class MessageListFragment : LegacyMessageListFragment()
