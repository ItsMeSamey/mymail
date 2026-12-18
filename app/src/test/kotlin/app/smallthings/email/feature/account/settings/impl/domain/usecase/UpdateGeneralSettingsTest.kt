package app.smallthings.email.feature.account.settings.impl.domain.usecase

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.eygraber.uri.Uri
import java.io.IOException
import kotlin.test.Test
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateGeneralSettingCommand

class UpdateGeneralSettingsTest {

    @Test
    fun `should update account profile`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val accountProfile = AccountProfile(
            id = accountId,
            name = "Test Account",
            color = 0xFF0000,
            avatar = Avatar.Icon(
                accountId = accountId,
                name = "star",
            ),
        )
        val newName = "Updated Account Name"
        val command = UpdateGeneralSettingCommand.UpdateName(newName)
        val repository = FakeAccountProfileRepository(
            initialAccountProfile = accountProfile,
        )
        val testSubject = UpdateGeneralSettings(repository, FakeAvatarImageRepository())

        // Act
        val result = testSubject(accountId, command)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertThat(repository.getById(accountId).firstOrNull()).isEqualTo(
            accountProfile.copy(name = newName),
        )
    }

    @Test
    fun `should update account profile for all general settings`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val accountProfile = AccountProfile(
            id = accountId,
            name = "Test Account",
            color = 0xFF0000,
            avatar = Avatar.Icon(
                accountId = accountId,
                name = "star",
            ),
        )
        val newName = "Updated Account Name"
        val newColor = 0x00FF00
        val commands = listOf(
            UpdateGeneralSettingCommand.UpdateName(newName),
            UpdateGeneralSettingCommand.UpdateColor(newColor),
        )
        val repository = FakeAccountProfileRepository(
            initialAccountProfile = accountProfile,
        )
        val testSubject = UpdateGeneralSettings(repository, FakeAvatarImageRepository())

        // Act
        commands.forEach { command ->
            testSubject(accountId, command)
        }

        // Assert
        assertThat(repository.getById(accountId).firstOrNull()).isEqualTo(
            accountProfile.copy(
                name = newName,
                color = newColor,
            ),
        )
    }

    @Test
    fun `should emit NotFound when account profile not found`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val command = UpdateGeneralSettingCommand.UpdateName("Updated Account Name")
        val repository = FakeAccountProfileRepository()
        val testSubject = UpdateGeneralSettings(repository, FakeAvatarImageRepository())

        // Act
        val result = testSubject(accountId, command)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((result as Outcome.Failure).error).isInstanceOf(AccountSettingError.NotFound::class)
    }

    @Test
    fun `should update avatar when UpdateAvatar command is used`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val accountProfile = AccountProfile(
            id = accountId,
            name = "Test Account",
            color = 0xFF0000,
            avatar = Avatar.Icon(
                accountId = accountId,
                name = "star",
            ),
        )
        val imageAvatar = Avatar.Image(
            accountId = accountId,
            uri = "avatar://uri",
        )
        val repository = FakeAccountProfileRepository(initialAccountProfile = accountProfile)
        val testSubject = UpdateGeneralSettings(repository, FakeAvatarImageRepository())

        // Act
        val result = testSubject(accountId, UpdateGeneralSettingCommand.UpdateAvatar(imageAvatar))

        // Assert
        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertThat(repository.getById(accountId).firstOrNull()).isEqualTo(
            accountProfile.copy(avatar = imageAvatar),
        )
    }

    @Test
    fun `should emit NotFound when updating avatar for non-existing account`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val imageAvatar = Avatar.Image(
            accountId = accountId,
            uri = "avatar://uri",
        )
        val repository = FakeAccountProfileRepository()
        val testSubject = UpdateGeneralSettings(repository, FakeAvatarImageRepository())

        // Act
        val result = testSubject(accountId, UpdateGeneralSettingCommand.UpdateAvatar(imageAvatar))

        // Assert
        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((result as Outcome.Failure).error).isInstanceOf(AccountSettingError.NotFound::class)
    }

    @Test
    fun `changing image to monogram cleans obsolete files only after profile commit`() = runTest {
        val id = AccountIdFactory.create()
        val profile = AccountProfile(id, "Account", 0, Avatar.Image(id, "file:///old.jpg"))
        val replacement = Avatar.Monogram(id, "A")
        val profiles = FakeAccountProfileRepository(initialAccountProfile = profile)
        var cleaned = false
        val images = object : AvatarImageRepository by FakeAvatarImageRepository() {
            override suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?) {
                assertThat(profiles.getById(id).firstOrNull()?.avatar).isEqualTo(replacement)
                assertThat(currentImageUri).isEqualTo(null)
                cleaned = true
            }
        }

        val result = UpdateGeneralSettings(profiles, images)(id, UpdateGeneralSettingCommand.UpdateAvatar(replacement))

        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertThat(cleaned).isTrue()
    }

    @Test
    fun `failed monogram commit does not clean referenced image`() = runTest {
        val id = AccountIdFactory.create()
        val profile = AccountProfile(id, "Account", 0, Avatar.Image(id, "file:///old.jpg"))
        val original = FakeAccountProfileRepository(initialAccountProfile = profile)
        val profiles = object : AccountProfileRepository by original {
            override suspend fun update(accountProfile: AccountProfile) {
                throw IOException("write failed")
            }
        }
        var cleaned = false
        val images = object : AvatarImageRepository by FakeAvatarImageRepository() {
            override suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?) {
                cleaned = true
            }
        }

        val result = UpdateGeneralSettings(profiles, images)(
            id,
            UpdateGeneralSettingCommand.UpdateAvatar(Avatar.Monogram(id, "A")),
        )

        assertThat((result as Outcome.Failure).error).isInstanceOf(AccountSettingError.StorageError::class)

        assertThat(cleaned).isFalse()
        assertThat(original.getById(id).firstOrNull()).isEqualTo(profile)
    }
}
