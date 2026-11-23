package app.smallthings.email.feature.account.settings.impl.ui.general

import android.graphics.drawable.Drawable
import android.graphics.drawable.ColorDrawable
import assertk.all
import assertk.assertThat
import assertk.assertions.any
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.none
import assertk.assertions.prop
import kotlin.test.Test
import kotlinx.collections.immutable.persistentListOf
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.validation.input.IntegerInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.DefaultAvatarIcons
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateAccountNameError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError
import app.smallthings.email.feature.account.settings.impl.domain.usecase.FakeMonogramCreator
import app.smallthings.email.feature.account.storage.profile.AvatarDto

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28])
internal class GeneralSettingsBuilderTest {

    private val accountId = AccountIdFactory.create()

    private val resources = object : StringsResourceManager {
        override fun stringResource(resourceId: Int): String = "String for $resourceId"

        override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String = stringResource(resourceId)
    }
    private val monogramCreator = FakeMonogramCreator()
    private val validator = object : GeneralSettingsContract.Validator {
        override fun validateName(name: String) = Outcome.success(Unit)
        override fun validateMonogram(monogram: String) = Outcome.success(Unit)
    }
    private val iconCatalog = object : AvatarIconCatalog<AvatarIcon<Drawable>> {

        private val folderIcon = object : AvatarIcon<Drawable> {
            override val id: String = "folder"
            override val icon: Drawable = ColorDrawable(0)
        }

        override val defaultIcon: AvatarIcon<Drawable> = DefaultAvatarIcons.Person

        override fun get(id: String): AvatarIcon<Drawable> {
            return when (id) {
                "star" -> DefaultAvatarIcons.Star
                "person" -> DefaultAvatarIcons.Person
                "folder" -> folderIcon
                else -> defaultIcon
            }
        }

        override fun all() = listOf(
            DefaultAvatarIcons.Star,
            DefaultAvatarIcons.Person,
            folderIcon,
        )

        override fun contains(id: String) = all().any { it.id == id }
    }

    @Test
    fun `should always include profile, name, color, and folder settings`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(false),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0x123456),
            avatar = null,
        )

        // Act
        val settings = builder.build(accountId, state) {}

        // Assert
        assertThat(settings[0]).all {
            isInstanceOf<SettingDecoration.Custom>()
            prop(Setting::id).isEqualTo(GeneralSettingId.PROFILE)
        }
        assertThat(settings[1]).all {
            isInstanceOf<SettingValue.Text>()
            prop(Setting::id).isEqualTo(GeneralSettingId.NAME)
        }
        assertThat(settings[2]).all {
            isInstanceOf<SettingValue.Color>()
            prop(Setting::id).isEqualTo(GeneralSettingId.COLOR)
        }
        assertThat(settings[3]).all {
            isInstanceOf<SettingValue.ActionText>()
            prop(Setting::id).isEqualTo(GeneralSettingId.FOLDER_VISIBILITY_AND_SORT)
        }
    }

    @Test
    fun `should include avatar setting only when feature flag is enabled`() {
        // Arrange enabled
        val builderEnabled = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "TB"),
            color = IntegerInputField(value = 0),
            avatar = null,
        )

        // Act
        val settingsWith = builderEnabled.build(accountId, state) {}

        // Assert
        assertThat(settingsWith).any {
            it.isInstanceOf<SettingValue.SegmentedButton<*>>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_OPTIONS)
        }

        // Arrange disabled
        val builderDisabled = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(false),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )

        // Act
        val settingsWithout = builderDisabled.build(accountId, state) {}

        // Assert
        assertThat(settingsWithout).none {
            it.isInstanceOf<SettingValue.SegmentedButton<*>>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_OPTIONS)
        }
    }

    @Test
    fun `avatar selection should match provided avatar or default to monogram`() {
        // Monogram
        assertSelectedAvatarOption(
            avatar = Avatar.Monogram(accountId = accountId, value = "AB"),
            expectedOptionId = "avatar_monogram",
        )
        // Image
        assertSelectedAvatarOption(
            avatar = Avatar.Image(accountId = accountId, uri = "uri"),
            expectedOptionId = "avatar_image",
        )
        // Icon
        assertSelectedAvatarOption(
            avatar = Avatar.Icon(accountId = accountId, name = "icon"),
            expectedOptionId = "avatar_icon",
        )
        // Null defaults to monogram
        assertSelectedAvatarOption(
            avatar = null,
            expectedOptionId = "avatar_monogram",
        )
    }

    @Test
    fun `should include monogram setting when avatar is monogram and feature flag is enabled and use description`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Monogram(accountId = accountId, value = "TB"),
        )

        // Act
        val settings = builder.build(accountId, state) {}

        // Assert
        val monogramSetting = settings.firstOrNull { it.id == GeneralSettingId.AVATAR_MONOGRAM }
        assertThat(monogramSetting).isNotNull()
        val textSetting = monogramSetting as SettingValue.Text
        assertThat(textSetting.value).isEqualTo("TB")
        assertThat(
            textSetting.description(),
        ).isEqualTo(resources.stringResource(R.string.account_settings_general_avatar_monogram_description))
    }

    @Test
    fun `should map validation errors to resource provider strings`() {
        // Arrange: validator that fails for both name and monogram
        val failingValidator = object : GeneralSettingsContract.Validator {
            override fun validateName(name: String): Outcome<Unit, ValidateAccountNameError> =
                Outcome.failure(ValidateAccountNameError.EmptyName)

            override fun validateMonogram(monogram: String): Outcome<Unit, ValidateMonogramError> =
                Outcome.failure(ValidateMonogramError.TooLongMonogram)
        }
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = failingValidator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = ""),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Monogram(accountId = accountId, value = "TB"),
        )

        // Act
        val settings = builder.build(accountId, state) {}
        val nameSetting = settings.first { it.id == GeneralSettingId.NAME } as SettingValue.Text
        val monogramSetting = settings.first { it.id == GeneralSettingId.AVATAR_MONOGRAM } as SettingValue.Text

        // Assert: name empty error and monogram too long error come from resource provider
        assertThat(nameSetting.validate("")).isEqualTo(
            resources.stringResource(R.string.account_settings_general_name_error_empty),
        )
        assertThat(monogramSetting.validate("TOO_LONG")).isEqualTo(
            resources.stringResource(R.string.account_settings_general_avatar_monogram_error_too_long),
        )
    }

    private fun assertSelectedAvatarOption(
        avatar: Avatar?,
        expectedOptionId: String,
    ) {
        // Assert
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = avatar,
        )

        // Act
        val settings = builder.build(accountId, state) {}
        val avatarSetting = settings.firstOrNull { it.id == GeneralSettingId.AVATAR_OPTIONS }

        // Assert
        assertThat(avatarSetting).isNotNull()
        val compact = avatarSetting as SettingValue.SegmentedButton<*>
        assertThat(compact.options.size).isEqualTo(3)
        assertThat(compact.value.id).isEqualTo(expectedOptionId)
    }

    private fun enabled(isEnabled: Boolean): FeatureFlagProvider = FeatureFlagProvider { key: FeatureFlagKey ->
        when (key) {
            GeneratedFeatureFlagKey.ENABLE_AVATAR_CUSTOMIZATION -> {
                if (isEnabled) FeatureFlagResult.Enabled else FeatureFlagResult.Disabled
            }

            else -> FeatureFlagResult.Enabled
        }
    }

    @Test
    fun `should show icon picker only when avatar is icon and feature flag enabled`() {
        // Arrange: enabled + avatar icon
        val builderEnabled = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val stateIcon = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Icon(accountId = accountId, name = "star"),
        )
        val settingsIcon = builderEnabled.build(accountId, stateIcon) {}
        assertThat(settingsIcon).any {
            it.isInstanceOf<SettingValue.IconList>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_ICON)
        }

        // Arrange: enabled + avatar monogram
        val stateMonogram = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Monogram(accountId = accountId, value = "TB"),
        )
        val settingsMonogram = builderEnabled.build(accountId, stateMonogram) {}
        assertThat(settingsMonogram).none {
            it.isInstanceOf<SettingValue.IconList>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_ICON)
        }

        // Arrange: disabled + avatar icon
        val builderDisabled = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(false),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val settingsDisabled = builderDisabled.build(accountId, stateIcon) {}
        assertThat(settingsDisabled).none {
            it.isInstanceOf<SettingValue.SegmentedButton<*>>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_ICON)
        }
    }

    @Test
    fun `icon list should include all catalog names`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Icon(accountId = accountId, name = iconCatalog.defaultIcon.id),
        )

        // Act
        val settings = builder.build(accountId, state) {}
        val iconSetting = settings.first { it.id == GeneralSettingId.AVATAR_ICON } as SettingValue.IconList

        // Assert
        assertThat(iconSetting.icons.map { it.id }).isEqualTo(iconCatalog.all().map { it.id })
    }

    @Test
    fun `icon picker should select default when avatar icon name unknown`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Icon(accountId = accountId, name = "unknown"),
        )

        // Act
        val settings = builder.build(accountId, state) {}
        val iconSetting = settings.firstOrNull { it.id == GeneralSettingId.AVATAR_ICON }

        // Assert
        assertThat(iconSetting).isNotNull()
        val iconList = iconSetting as SettingValue.IconList
        assertThat(iconList.value.id).isEqualTo(iconCatalog.defaultIcon.id)
    }

    @Test
    fun `icon picker should select correct icon when avatar icon name known`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Icon(accountId = accountId, name = "star"),
        )

        // Act
        val settings = builder.build(accountId, state) {}
        val iconSetting = settings.firstOrNull { it.id == GeneralSettingId.AVATAR_ICON }

        // Assert
        assertThat(iconSetting).isNotNull()
        val iconList = iconSetting as SettingValue.IconList
        assertThat(iconList.value.id).isEqualTo("star")
    }

    @Test
    fun `should include avatar image setting only when avatar is image and feature flag enabled`() {
        // Arrange (enabled + image)
        val builderEnabled = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val stateImage = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Image(accountId = accountId, uri = "content://picked/image.jpg"),
        )

        // Act
        val settingsEnabled = builderEnabled.build(accountId, stateImage) {}

        // Assert
        assertThat(settingsEnabled).any {
            it.isInstanceOf<SettingDecoration.Custom>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_IMAGE)
        }

        // Arrange (disabled + image)
        val builderDisabled = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(false),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )

        // Act
        val settingsDisabled = builderDisabled.build(accountId, stateImage) {}

        // Assert
        assertThat(settingsDisabled).none {
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_IMAGE)
        }
    }

    @Test
    fun `avatar segmented options should contain expected default values`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            featureFlagProvider = enabled(true),
            monogramCreator = monogramCreator,
            validator = validator,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = null,
        )

        // Act
        val settings = builder.build(accountId, state) {}
        val segmented = settings.first { it.id == GeneralSettingId.AVATAR_OPTIONS } as SettingValue.SegmentedButton<*>

        // Assert defaults inside options
        val monogram = segmented.options.first { it.id == "avatar_monogram" }.value as Avatar.Monogram
        val image = segmented.options.first { it.id == "avatar_image" }.value as Avatar.Image
        val icon = segmented.options.first { it.id == "avatar_icon" }.value as Avatar.Icon

        assertThat(monogram.value).isEqualTo(monogramCreator.create("Email", null))
        assertThat(image.uri).isEqualTo(AvatarDto.PLACEHOLDER_IMAGE_URI)
        assertThat(icon.name).isEqualTo(iconCatalog.defaultIcon.id)
    }

    private companion object {
        val ACCOUNT_COLORS = persistentListOf(0xFF0000, 0x00FF00, 0x0000FF)
    }
}
