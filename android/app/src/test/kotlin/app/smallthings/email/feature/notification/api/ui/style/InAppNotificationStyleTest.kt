package app.smallthings.email.feature.notification.api.ui.style

import app.smallthings.email.feature.notification.api.ui.style.builder.MAX_LINES
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import kotlin.test.Test

@Suppress("MaxLineLength")
class InAppNotificationStyleTest {
    @Test
    fun `inAppNotificationStyle dsl should create a banner inline in-app notification style`() {
        // Arrange
        val expectedStyle = InAppNotificationStyle.BannerInlineNotification

        // Act
        val inAppStyle = inAppNotificationStyle { bannerInline() }

        // Assert
        assertThat(inAppStyle).isEqualTo(expectedStyle)
    }

    @Test
    fun `inAppNotificationStyle dsl should create a banner global in-app notification style`() {
        // Arrange
        val priority = NotificationPriority(1u)
        val expectedStyle = InAppNotificationStyle.BannerGlobalNotification(priority = priority)

        // Act
        val inAppStyle = inAppNotificationStyle { bannerGlobal(priority = priority) }

        // Assert
        assertThat(inAppStyle).isEqualTo(expectedStyle)
    }

    @Test
    fun `inAppNotificationStyle dsl should create a snackbar in-app notification style`() {
        // Arrange
        val expectedStyle = InAppNotificationStyle.SnackbarNotification()

        // Act
        val inAppStyle = inAppNotificationStyle { snackbar() }

        // Assert
        assertThat(inAppStyle).isEqualTo(expectedStyle)
    }

    @Test
    fun `inAppNotificationStyle dsl should create a snackbar with 30 seconds duration in-app notification style`() {
        // Arrange
        val duration = SnackbarDuration.Short
        val expectedStyle = InAppNotificationStyle.SnackbarNotification(duration)

        // Act
        val inAppStyle = inAppNotificationStyle { snackbar(duration = duration) }

        // Assert
        assertThat(inAppStyle).isEqualTo(expectedStyle)
    }

    @Test
    fun `inAppNotificationStyle dsl should create a dialog in-app notification style`() {
        // Arrange
        val expectedStyle = InAppNotificationStyle.DialogNotification

        // Act
        val inAppStyle = inAppNotificationStyle { dialog() }

        // Assert
        assertThat(inAppStyle).isEqualTo(expectedStyle)
    }

    @Test
    fun `inAppNotificationStyle dsl should not create multiple styles in-app notification style`() {
        // Arrange
        val firstStyle = InAppNotificationStyle.BannerInlineNotification::class.simpleName
        val secondStyle = InAppNotificationStyle.BannerGlobalNotification::class.simpleName
        val expectedErrorMessage = "An in-app notification can only have one type of style. " +
            "Current style is $firstStyle, trying to set $secondStyle."

        // Act
        val actual = assertFailure {
            inAppNotificationStyle {
                bannerInline()
                bannerGlobal()
                snackbar()
                dialog()
            }
        }

        // Assert
        actual
            .isInstanceOf<IllegalStateException>()
            .hasMessage(expectedErrorMessage)
    }

    @Test
    fun `inAppNotificationStyle dsl should throw IllegalStateException when bannerInline style is added multiple times`() {
        // Arrange
        val styleName = InAppNotificationStyle.BannerInlineNotification::class.simpleName
        val expectedErrorMessage = "An in-app notification can only have one type of style. " +
            "Current style is $styleName, trying to set $styleName."

        // Act
        val actual = assertFailure {
            inAppNotificationStyle {
                bannerInline()
                bannerInline()
                bannerInline()
            }
        }

        // Assert
        actual
            .isInstanceOf<IllegalStateException>()
            .hasMessage(expectedErrorMessage)
    }

    @Test
    fun `inAppNotificationStyle dsl should throw IllegalStateException when bannerGlobal style is added multiple times`() {
        // Arrange
        val styleName = InAppNotificationStyle.BannerGlobalNotification::class.simpleName
        val expectedErrorMessage = "An in-app notification can only have one type of style. " +
            "Current style is $styleName, trying to set $styleName."

        // Act
        val actual = assertFailure {
            inAppNotificationStyle {
                bannerGlobal()
                bannerGlobal()
                bannerGlobal()
            }
        }

        // Assert
        actual
            .isInstanceOf<IllegalStateException>()
            .hasMessage(expectedErrorMessage)
    }

    @Test
    fun `inAppNotificationStyle dsl should throw IllegalStateException when snackbar style is added multiple times`() {
        // Arrange
        val styleName = InAppNotificationStyle.SnackbarNotification::class.simpleName
        val expectedErrorMessage = "An in-app notification can only have one type of style. " +
            "Current style is $styleName, trying to set $styleName."

        // Act
        val actual = assertFailure {
            inAppNotificationStyle {
                snackbar()
                snackbar(duration = SnackbarDuration.Short)
                snackbar(duration = SnackbarDuration.Long)
            }
        }

        // Assert
        actual
            .isInstanceOf<IllegalStateException>()
            .hasMessage(expectedErrorMessage)
    }

    @Test
    fun `inAppNotificationStyle dsl should throw IllegalStateException when in-app notification style is called without any style configuration`() {
        // Arrange & Act
        val exception = assertFailure {
            inAppNotificationStyle {
                // intentionally empty.
            }
        }

        // Assert
        exception
            .isInstanceOf<IllegalStateException>()
            .hasMessage("You must pick one in-app notification style.")
    }
}

@Suppress("MaxLineLength")
class SystemNotificationStyleTest {
    @Test
    fun `systemNotificationStyle dsl should create inbox system notification style`() {
        // Arrange
        val title = "The title"
        val summary = "The summary"
        val expected = SystemNotificationStyle.InboxStyle(
            bigContentTitle = title,
            summary = summary,
            lines = listOf(),
        )

        // Act
        val systemStyle = systemNotificationStyle {
            inbox {
                title(title)
                summary(summary)
            }
        }

        // Assert
        assertThat(systemStyle)
            .isInstanceOf<SystemNotificationStyle.InboxStyle>()
            .isEqualTo(expected)
    }

    @Test
    fun `systemNotificationStyle dsl should create inbox system notification style with multiple lines`() {
        // Arrange
        val title = "The title"
        val summary = "The summary"
        val contentLines = List(size = 5) {
            "line $it"
        }
        val expected = SystemNotificationStyle.InboxStyle(
            bigContentTitle = title,
            summary = summary,
            lines = contentLines,
        )

        // Act
        val systemStyle = systemNotificationStyle {
            inbox {
                title(title)
                summary(summary)
                for (line in contentLines) {
                    line(line)
                }
            }
        }

        // Assert
        assertThat(systemStyle)
            .isInstanceOf<SystemNotificationStyle.InboxStyle>()
            .isEqualTo(expected)
    }

    @Test
    fun `systemNotificationStyle dsl should create big text system notification style`() {
        // Arrange
        val bigText = "The ${"big ".repeat(n = 1000)}text"

        // Act
        val systemStyle = systemNotificationStyle {
            bigText(bigText)
        }

        // Assert
        assertThat(systemStyle)
            .isInstanceOf<SystemNotificationStyle.BigTextStyle>()
            .prop(SystemNotificationStyle.BigTextStyle::text)
            .isEqualTo(bigText)
    }

    @Test
    fun `systemNotificationStyle dsl should throw IllegalStateException when inbox system notification is missing title`() {
        // Arrange & Act
        val exception = assertFailure {
            systemNotificationStyle {
                inbox {
                    summary("summary")
                }
            }
        }

        // Assert
        exception
            .isInstanceOf<IllegalStateException>()
            .hasMessage("The inbox notification's title is required")
    }

    @Test
    fun `systemNotificationStyle dsl should throw IllegalStateException when inbox system notification is missing summary`() {
        // Arrange & Act
        val exception = assertFailure {
            systemNotificationStyle {
                inbox {
                    title("title")
                }
            }
        }

        // Assert
        exception
            .isInstanceOf<IllegalStateException>()
            .hasMessage("The inbox  notification's summary is required")
    }

    @Suppress("VisibleForTests")
    @Test
    fun `systemNotificationStyle dsl should throw IllegalArgumentException when inbox system notification adds more then 5 lines`() {
        // Arrange
        val lines = List(size = MAX_LINES + 1) { "line $it" }

        // Act
        val exception = assertFailure {
            systemNotificationStyle {
                inbox {
                    title("title")
                    summary("summary")
                    lines(lines = lines.toTypedArray())
                }
            }
        }

        // Assert
        exception
            .isInstanceOf<IllegalArgumentException>()
            .hasMessage("The maximum number of lines for a inbox notification is $MAX_LINES")
    }

    @Test
    fun `systemNotificationStyle dsl should throw IllegalStateException when system notification style set both big text and inbox styles`() {
        // Arrange
        val bigText = "The ${"big ".repeat(n = 1000)}text"

        // Act
        val exception = assertFailure {
            systemNotificationStyle {
                bigText(bigText)
                inbox {
                    title("title")
                    summary("summary")
                }
            }
        }

        // Assert
        exception
            .isInstanceOf<IllegalStateException>()
            .hasMessage("A system notification can either have a BigText or InboxStyle, not both.")
    }

    @Test
    fun `systemNotificationStyle dsl should throw IllegalStateException when system notification style is called without any style configuration`() {
        // Arrange & Act
        val exception = assertFailure {
            systemNotificationStyle {
                // intentionally empty.
            }
        }

        // Assert
        exception
            .isInstanceOf<IllegalStateException>()
            .hasMessage("You must configure at least one of the following styles: bigText or inbox.")
    }
}
