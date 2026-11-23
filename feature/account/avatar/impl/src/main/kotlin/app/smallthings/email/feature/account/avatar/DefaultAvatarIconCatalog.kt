package app.smallthings.email.feature.account.avatar

import android.graphics.drawable.Drawable

/**
 * Default avatar icon catalog using [DefaultAvatarIcons].
 */
class DefaultAvatarIconCatalog : AvatarIconCatalog<AvatarIcon<Drawable>> {

    override val defaultIcon: AvatarIcon<Drawable> = DefaultAvatarIcons.Person

    override fun get(id: String): AvatarIcon<Drawable> {
        return DefaultAvatarIcons.entries.firstOrNull { it.id == id.lowercase() } ?: defaultIcon
    }

    override fun all(): List<AvatarIcon<Drawable>> = DefaultAvatarIcons.entries

    override fun contains(id: String): Boolean = DefaultAvatarIcons.entries.any { it.id == id.lowercase() }
}
