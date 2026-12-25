package app.smallthings.email.feature.account.profile

import app.smallthings.email.feature.account.Account
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import kotlinx.coroutines.flow.Flow

/**
 * Data class representing an account profile.
 *
 * @property id The unique identifier of the account profile.
 * @property name The name of the account.
 * @property color The color associated with the account.
 * @property avatar The [Avatar] representing the avatar of the account.
 */
data class AccountProfile(
    override val id: AccountId,
    val name: String,
    val color: Int,
    val avatar: Avatar,
) : Account

/**
 * Repository interface for managing account profiles.
 */
interface AccountProfileRepository {

    /**
     * Gets all account profiles as a flow.
     *
     * @return A flow emitting a list of all account profiles.
     */
    fun getAll(): Flow<List<AccountProfile>>

    /**
     * Gets an account profile by its ID as a flow.
     *
     * @param id The ID of the account.
     * @return A flow emitting the account profile or null if not found.
     */
    fun getById(id: AccountId): Flow<AccountProfile?>

    /**
     * Updates the given account profile.
     *
     * @param accountProfile The account profile to update.
     */
    suspend fun update(accountProfile: AccountProfile)
}
