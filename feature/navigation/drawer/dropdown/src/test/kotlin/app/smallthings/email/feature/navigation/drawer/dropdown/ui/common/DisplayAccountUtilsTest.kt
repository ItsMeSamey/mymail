package app.smallthings.email.feature.navigation.drawer.dropdown.ui.common

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount

class DisplayAccountUtilsTest {

    @Test
    fun `unified account uses group icon by default`() {
        // Arrange
        val unified = UnifiedDisplayAccount(
            unreadMessageCount = 0,
            starredMessageCount = 0,
            hasError = false,
        )

        // Act
        val avatar = getDisplayAccountAvatar(unified)

        // Assert
        assertThat(avatar).isEqualTo(
            Avatar.Icon(
                accountId = UnifiedAccountId,
                name = "group",
            ),
        )
    }

    @Test
    fun `mail account returns its provided avatar`() {
        // Arrange
        val providedAvatar = Avatar.Icon(
            accountId = AccountIdFactory.create(),
            name = "star",
        )
        val mail = MailDisplayAccount(
            id = AccountIdFactory.create(),
            name = "Account",
            email = "user@example.com",
            color = 0x123456,
            avatar = providedAvatar,
            unreadMessageCount = 5,
            starredMessageCount = 1,
            hasError = false,
            hasAutoExpandFolder = false,
        )

        // Act
        val avatar = getDisplayAccountAvatar(mail)

        // Assert
        assertThat(avatar).isEqualTo(providedAvatar)
    }
}
