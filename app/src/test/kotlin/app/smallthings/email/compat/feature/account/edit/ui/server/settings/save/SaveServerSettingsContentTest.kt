package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.common.ui.NativeAccountStatusContent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class SaveServerSettingsContentTest {
    @Test
    fun `same key retains spinner and message and loading wins over a stale error`() {
        val owner = Owner()
        val content = SaveServerSettingsContent(RuntimeEnvironment.getApplication(), owner)
        try {
            val loadingWithError = SaveServerSettingsContract.State(
                isLoading = true,
                error = SaveServerSettingsContract.Failure.SaveServerSettingsFailed("first"),
            )
            content.bind(loadingWithError)
            val progress = content.descendants().filterIsInstance<NativeIndeterminateProgressView>().single()
            val message = content.descendants().filterIsInstance<TextView>().first()
            assertEquals(content.context.getString(R.string.account_edit_save_server_settings_loading_message),
                message.text.toString())
            assertEquals(View.VISIBLE, progress.visibility)

            content.bind(loadingWithError.copy())
            assertSame(progress, content.descendants().filterIsInstance<NativeIndeterminateProgressView>().single())
            assertSame(message, content.descendants().filterIsInstance<TextView>().first())

            content.bind(loadingWithError.copy(isLoading = false))
            assertEquals(content.context.getString(R.string.account_edit_save_server_settings_error_message),
                message.text.toString())
            assertEquals(View.GONE, progress.visibility)

            content.bind(SaveServerSettingsContract.State(isLoading = false))
            assertEquals(content.context.getString(R.string.account_edit_save_server_settings_success_message),
                message.text.toString())
            assertEquals(View.VISIBLE, progress.visibility)
            assertSame(progress, content.descendants().filterIsInstance<NativeIndeterminateProgressView>().single())
        } finally {
            owner.registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test
    fun `configuration settles outgoing actor without replacing live spinner or current key`() {
        val owner = Owner()
        val content = SaveServerSettingsContent(RuntimeEnvironment.getApplication(), owner)
        try {
            content.bind(SaveServerSettingsContract.State(isLoading = true))
            val spinner = content.descendants().filterIsInstance<NativeIndeterminateProgressView>().single()
            val host = content.descendants().filterIsInstance<NativeAccountStatusContent>().single()
            // Seed the real native sampler directly; no Robolectric frame-loop idling is required.
            val field = NativeAccountStatusContent::class.java.getDeclaredField("motion").apply { isAccessible = true }
            val motion = field.get(host) as AccountStatusMotion
            motion.target(AccountStatusContentKey(false, null), animate = true)
            assertTrue(motion.running)
            val current = motion.current
            val body = host.getChildAt(0)
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            val snapshotType = NativeAccountStatusContent::class.java.declaredClasses.single {
                it.simpleName == "Snapshot"
            }
            val constructor = snapshotType.getDeclaredConstructor(
                Bitmap::class.java, Rect::class.java,
                Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
            ).apply { isAccessible = true }
            val snapshotsField = NativeAccountStatusContent::class.java.getDeclaredField("snapshots").apply {
                isAccessible = true
            }
            @Suppress("UNCHECKED_CAST")
            val snapshots = snapshotsField.get(host) as MutableMap<AccountStatusContentKey, Any>
            snapshots[AccountStatusContentKey(true, null)] =
                constructor.newInstance(bitmap, Rect(0, 0, 2, 2), 2, 2)
            assertEquals(1, snapshots.size)
            content.dispatchConfigurationChanged(Configuration(content.resources.configuration).apply {
                fontScale += 0.1f
            })
            assertFalse(motion.running)
            assertSame(current, motion.current)
            assertEquals(1, motion.layers.size)
            assertTrue(snapshots.isEmpty())
            assertTrue(bitmap.isRecycled)
            assertSame(body, host.getChildAt(0))
            assertEquals(1f, body.alpha, 0f)
            assertEquals(1f, body.scaleX, 0f)
            assertEquals(1f, body.scaleY, 0f)
            assertSame(spinner, content.descendants().filterIsInstance<NativeIndeterminateProgressView>().single())
        } finally {
            owner.registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
        override val lifecycle: Lifecycle get() = registry
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }
}
