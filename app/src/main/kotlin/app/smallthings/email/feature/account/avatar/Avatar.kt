package app.smallthings.email.feature.account.avatar

import app.smallthings.email.feature.account.AccountId
import com.eygraber.uri.Uri
import java.text.BreakIterator

/**
 * Sealed interface representing the avatar of an account.
 */
sealed interface Avatar {
    val accountId: AccountId

    data class Monogram(
        override val accountId: AccountId,
        val value: String,
    ) : Avatar

    data class Image(
        override val accountId: AccountId,
        val uri: String,
    ) : Avatar

    data class Icon(
        override val accountId: AccountId,
        val name: String,
    ) : Avatar
}

/**
 * Represents an icon that can be used for user avatars.
 *
 * @param TIcon The type representing the icon, e.g., an Android Drawable.
 */
interface AvatarIcon<TIcon> {
    val id: String
    val icon: TIcon
}

/**
 * A catalog that provides a collection of icons suitable for user avatars.
 *
 * The [defaultIcon] must always be present in [all].
 *
 * @param TIcon The AvatarIcon type used in the catalog.
 */
interface AvatarIconCatalog<TIcon : AvatarIcon<*>> {

    /**
     * The default icon to use when an unknown icon id is requested.
     */
    val defaultIcon: TIcon

    /**
     * Returns the [TIcon] associated with the given [id].
     *
     * If the name is not found, it returns the [defaultIcon].
     *
     * @param id The stable, case-insensitive string identifier for the icon.
     * @return The corresponding [TIcon].
     */
    fun get(id: String): TIcon

    /**
     * Returns a list of all available icons in the catalog.
     */
    fun all(): List<TIcon>

    /**
     * Checks if an icon exists in the catalog.
     *
     * @param id The stable, case-insensitive string identifier for the icon.
     */
    fun contains(id: String): Boolean
}

/**
 * Repository for managing avatar images.
 */
interface AvatarImageRepository {

    /**
     * Stages a new avatar image without removing the currently published image.
     *
     * @param id The ID of the account.
     * @param imageUri The new avatar image uri.
     * @return The URI to publish in the account profile before calling [deleteUnused].
     */
    suspend fun update(id: AccountId, imageUri: Uri): Uri

    /**
     * Deletes managed avatar images after the account metadata has been removed.
     */
    suspend fun delete(id: AccountId)

    /** Removes unused managed images after the profile has been persisted. */
    suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?)

    /** Deletes a managed image produced by [update] after the caller confirms it is unpublished. */
    suspend fun discard(id: AccountId, imageUri: Uri)
}

/**
 * Interface for creating a monogram based on a name or email address.
 *
 * This interface is used to generate a monogram, which is typically the initials of a person's name,
 * or a representation based on an email address. Implementations should handle null or empty inputs gracefully.
 */
fun interface AvatarMonogramCreator {
    /**
     * Creates a monogram for the given name or email.
     *
     * @param name The name to generate a monogram for.
     * @param email The email address to generate a monogram for.
     * @return A string representing the monogram, or an empty string if the name or email is null or empty.
     */
    fun create(name: String?, email: String?): String
}

/**
 * Creates a monogram based on a name or email address.
 *
 * This implementation generates a monogram by taking the first two grapheme clusters of the name or
 * email, removing spaces, and converting them to uppercase. Grapheme clusters are used so that
 * multi-code-point characters such as emoji (including ZWJ sequences like 🐦‍🔥) are kept intact
 * instead of being split into their individual code points.
 */
class DefaultAvatarMonogramCreator : AvatarMonogramCreator {
    override fun create(name: String?, email: String?): String {
        return if (name != null && name.isNotEmpty()) {
            composeAvatarMonogram(name)
        } else if (email != null && email.isNotEmpty()) {
            composeAvatarMonogram(email)
        } else {
            AVATAR_MONOGRAM_DEFAULT
        }
    }

    private fun composeAvatarMonogram(name: String): String {
        return name.replace(" ", "").takeGraphemeClusters(MONOGRAM_LENGTH).uppercase()
    }

    /**
     * Returns the first [count] grapheme clusters of this string, or the whole string if it contains
     * fewer than [count] clusters.
     */
    private fun String.takeGraphemeClusters(count: Int): String {
        if (isEmpty() || count <= 0) {
            return ""
        }
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(this)
        var boundary = iterator.first()
        repeat(count) {
            val next = iterator.next()
            boundary = if (next == BreakIterator.DONE) length else next
        }
        return substring(0, boundary)
    }

    private companion object {
        private const val AVATAR_MONOGRAM_DEFAULT = "XX"
        private const val MONOGRAM_LENGTH = 2
    }
}
