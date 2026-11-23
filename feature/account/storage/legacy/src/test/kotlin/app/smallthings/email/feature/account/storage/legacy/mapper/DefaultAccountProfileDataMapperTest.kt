package app.smallthings.email.feature.account.storage.legacy.mapper

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.account.fake.FakeAccountAvatarData.AVATAR_IMAGE_URI
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.account.fake.FakeAccountProfileData.PROFILE_COLOR
import app.smallthings.email.account.fake.FakeAccountProfileData.PROFILE_NAME
import app.smallthings.email.account.fake.FakeAccountProfileData.createAccountProfile
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import org.junit.Test

class DefaultAccountProfileDataMapperTest {

    @Test
    fun `toDomain should convert ProfileDto to AccountProfile`() {
        // Arrange
        val dto = createProfileDto()
        val expected = createAccountProfile()

        val testSubject = DefaultAccountProfileDataMapper(
            avatarMapper = FakeAvatarDataMapper(
                dto = dto.avatar,
                domain = expected.avatar,
            ),
        )

        // Act
        val result = testSubject.toDomain(dto)

        // Assert
        assertThat(result.id).isEqualTo(expected.id)
        assertThat(result.name).isEqualTo(expected.name)
        assertThat(result.color).isEqualTo(expected.color)
        assertThat(result.avatar).isEqualTo(expected.avatar)
    }

    @Test
    fun `toDto should convert AccountProfile to ProfileDto`() {
        // Arrange
        val domain = createAccountProfile()
        val expected = createProfileDto()

        val testSubject = DefaultAccountProfileDataMapper(
            avatarMapper = FakeAvatarDataMapper(
                dto = expected.avatar,
                domain = domain.avatar,
            ),
        )

        // Act
        val result = testSubject.toDto(domain)

        // Assert
        assertThat(result.id).isEqualTo(expected.id)
        assertThat(result.name).isEqualTo(expected.name)
        assertThat(result.color).isEqualTo(expected.color)
        assertThat(result.avatar).isEqualTo(expected.avatar)
    }

    private companion object {
        fun createProfileDto(
            id: AccountId = ACCOUNT_ID,
            name: String = PROFILE_NAME,
            color: Int = PROFILE_COLOR,
            avatar: AvatarDto = AvatarDto(
                accountId = ACCOUNT_ID,
                avatarType = AvatarTypeDto.IMAGE,
                avatarMonogram = null,
                avatarImageUri = AVATAR_IMAGE_URI,
                avatarIconName = null,
            ),
        ): ProfileDto {
            return ProfileDto(
                id = id,
                name = name,
                color = color,
                avatar = avatar,
            )
        }
    }
}
