package app.smallthings.email.feature.account.settings.impl.ui.general

import android.graphics.drawable.Drawable
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import org.robolectric.RuntimeEnvironment
import org.smallthingz.ui.MaterialActionButton
import assertk.all
import assertk.assertThat
import assertk.assertions.any
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.none
import assertk.assertions.prop
import kotlin.test.Test
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.validation.input.IntegerInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.DefaultAvatarIcons
import app.smallthings.email.android.R

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28])
internal class GeneralSettingsBuilderTest {

    private val accountId = AccountIdFactory.create()

    private val resources = object : StringsResourceManager {
        override fun stringResource(resourceId: Int): String = "String for $resourceId"

        override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String = stringResource(resourceId)
    }
    private val iconCatalog = object : AvatarIconCatalog<AvatarIcon<Drawable>> {

        private val folderIcon = object : AvatarIcon<Drawable> {
            override val id: String = "folder"
            override val icon: Drawable = ColorDrawable(0)
        }

        override val defaultIcon = object : AvatarIcon<Drawable> {
            override val id: String = DefaultAvatarIcons.Person.id
            override val icon: Drawable = ColorDrawable(0xff112233.toInt())
        }

        override fun get(id: String): AvatarIcon<Drawable> {
            return when (id) {
                "star" -> DefaultAvatarIcons.Star
                "person" -> defaultIcon
                "folder" -> folderIcon
                else -> defaultIcon
            }
        }

        override fun all() = listOf(
            DefaultAvatarIcons.Star,
            defaultIcon,
            folderIcon,
        )

        override fun contains(id: String) = all().any { it.id == id }
    }

    @Test
    fun `should show profile, avatar options and color before an avatar is selected`() {
        // Arrange
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            iconCatalog = iconCatalog,
        )
        val state = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0x123456),
            avatar = null,
        )

        // Act
        val settings = builder.build(accountId, state, {}, {})

        // Assert
        assertThat(settings).hasSize(3)
        assertThat(settings[0]).all {
            isInstanceOf<SettingDecoration.Custom>()
            prop(Setting::id).isEqualTo(GeneralSettingId.PROFILE)
        }
        assertThat(settings[1]).all {
            isInstanceOf<SettingDecoration.Custom>()
            prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_OPTIONS)
        }
        assertThat(settings[2]).all {
            isInstanceOf<SettingValue.Color>()
            prop(Setting::id).isEqualTo(GeneralSettingId.COLOR)
        }
    }

    @Test
    fun `should show icon editor link only when avatar is icon`() {
        // Arrange an icon avatar
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            iconCatalog = iconCatalog,
        )
        val stateIcon = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Icon(accountId = accountId, name = "star"),
        )
        val settingsIcon = builder.build(accountId, stateIcon, {}, {})
        assertThat(settingsIcon).any {
            it.isInstanceOf<SettingValue.ActionText>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_ICON)
        }

        // Arrange a monogram avatar
        val stateMonogram = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Monogram(accountId = accountId, value = "TB"),
        )
        val settingsMonogram = builder.build(accountId, stateMonogram, {}, {})
        assertThat(settingsMonogram).none {
            it.isInstanceOf<SettingValue.ActionText>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_ICON)
        }
    }

    @Test
    fun `icon editor link only binds the exact preview or the existing default`() {
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            iconCatalog = iconCatalog,
        )
        for ((stored, expected) in listOf("folder" to "folder", "unknown" to "person", "FOLDER" to "person")) {
            val state = GeneralSettingsContract.State(
                name = StringInputField(value = "Email"),
                color = IntegerInputField(value = 0),
                avatar = Avatar.Icon(accountId = accountId, name = stored),
            )
            val settings = builder.build(accountId, state, {}, {})
            val link = settings.single { it.id == GeneralSettingId.AVATAR_ICON } as SettingValue.ActionText
            assertThat(link.icon()).isEqualTo(iconCatalog.get(expected).icon)
            assertThat(link.value).isEqualTo("")
        }
    }

    @Test
    fun `should include avatar image setting only when avatar is image`() {
        // Arrange an image avatar
        val builder = GeneralSettingsBuilder(
            resources = resources,
            accountColors = ACCOUNT_COLORS,
            iconCatalog = iconCatalog,
        )
        val stateImage = GeneralSettingsContract.State(
            name = StringInputField(value = "Email"),
            color = IntegerInputField(value = 0),
            avatar = Avatar.Image(accountId = accountId, uri = "content://picked/image.jpg"),
        )

        // Act
        val settings = builder.build(accountId, stateImage, {}, {})

        // Assert
        assertThat(settings).any {
            it.isInstanceOf<SettingDecoration.Custom>()
            it.prop(Setting::id).isEqualTo(GeneralSettingId.AVATAR_IMAGE)
        }
    }

    @Test
    fun `avatar modes bind the same ordered native controls and current checked mode`() {
        val builder = GeneralSettingsBuilder(resources, ACCOUNT_COLORS, iconCatalog)
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_Email_Light)
        val labels = listOf(
            R.string.account_settings_general_avatar_option_monogram,
            R.string.account_settings_general_avatar_option_icon,
            R.string.account_settings_general_avatar_option_image,
        ).map { resources.stringResource(it) }
        val cases = listOf(
            null to 0,
            Avatar.Monogram(accountId, "TB") to 0,
            Avatar.Icon(accountId, "star") to 1,
            Avatar.Image(accountId, "content://picked/image.jpg") to 2,
        )
        for ((avatar, selected) in cases) {
            val settings = builder.build(accountId, GeneralSettingsContract.State(avatar = avatar), {}, {})
            val modes = settings.single { it.id == GeneralSettingId.AVATAR_OPTIONS } as SettingDecoration.Custom
            val row = modes.customUi(context) as android.widget.LinearLayout
            val buttons = (0 until row.childCount).map { row.getChildAt(it) as MaterialActionButton }
            assertThat(buttons.map { it.label.toString() }).isEqualTo(labels)
            assertThat(buttons.map { it.isSelected }).isEqualTo(labels.indices.map { it == selected })
        }
    }

    @Test
    fun `monogram and icon links open the retained editor without a settings write`() {
        val builder = GeneralSettingsBuilder(resources, ACCOUNT_COLORS, iconCatalog)
        val opened = mutableListOf<AvatarEditorTarget>()
        val cases = listOf(
            Triple(Avatar.Monogram(accountId, "TB"), GeneralSettingId.AVATAR_MONOGRAM, AvatarEditorTarget.MONOGRAM),
            Triple(Avatar.Icon(accountId, "star"), GeneralSettingId.AVATAR_ICON, AvatarEditorTarget.ICON),
        )
        for ((avatar, rowId, target) in cases) {
            val settings = builder.build(
                accountId,
                GeneralSettingsContract.State(avatar = avatar),
                { error("Unexpected settings write: $it") },
                { opened += it },
            )
            val link = settings.single { it.id == rowId } as SettingValue.ActionText
            assertThat(link.value).isEqualTo(if (avatar is Avatar.Monogram) avatar.value else "")
            link.onClick()
            assertThat(opened.last()).isEqualTo(target)
        }
        assertThat(opened).isEqualTo(listOf(AvatarEditorTarget.MONOGRAM, AvatarEditorTarget.ICON))
    }

    private companion object {
        val ACCOUNT_COLORS = persistentListOf(0xFF0000, 0x00FF00, 0x0000FF)
    }
}
