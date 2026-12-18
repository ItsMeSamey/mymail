package app.smallthings.email.compat.core.android.common.camera

import android.content.Context
import android.net.Uri
import android.os.Bundle
import app.smallthings.email.compat.core.android.common.camera.CameraCaptureHandler.Companion.STATE_KEY_CAPTURED_IMAGE_URI
import app.smallthings.email.compat.core.android.common.camera.io.CaptureImageFileWriter
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

// Coverage for the process-death regression tracked in issue #11296:
// the captured-image URI was held in memory only, so an activity result
// arriving after process recreation threw
// UninitializedPropertyAccessException. These tests lock in the nullable
// getter and the save/restore round-trip that keeps the URI alive.
@RunWith(RobolectricTestRunner::class)
internal class CameraCaptureHandlerTest {

    private val fileWriter: CaptureImageFileWriter = mock()

    @Test
    fun `opening a second composer does not clear or replace the first camera result`() {
        val app = koinApplication {
            modules(cameraModule, module { single<Context> { mock() } })
        }
        try {
            val first = app.koin.get<CameraCaptureHandler>()
            val firstUri = Uri.parse("content://fixture-camera/first")
            first.restoreInstanceState(Bundle().apply { putParcelable(STATE_KEY_CAPTURED_IMAGE_URI, firstUri) })

            val second = app.koin.get<CameraCaptureHandler>()
            second.restoreInstanceState(null)
            assertThat(first.getCapturedImageUri()).isEqualTo(firstUri)
            assertThat(second.getCapturedImageUri()).isNull()

            val secondUri = Uri.parse("content://fixture-camera/second")
            second.restoreInstanceState(Bundle().apply { putParcelable(STATE_KEY_CAPTURED_IMAGE_URI, secondUri) })
            assertThat(first.getCapturedImageUri()).isEqualTo(firstUri)
            assertThat(second.getCapturedImageUri()).isEqualTo(secondUri)
        } finally {
            app.close()
        }
    }

    @Test
    fun `getCapturedImageUri returns null before openCamera has been called`() {
        val handler = CameraCaptureHandler(fileWriter)

        assertThat(handler.getCapturedImageUri()).isNull()
    }

    @Test
    fun `getCapturedImageUri returns null after restoreInstanceState with a null bundle`() {
        val handler = CameraCaptureHandler(fileWriter)

        handler.restoreInstanceState(savedInstanceState = null)

        assertThat(handler.getCapturedImageUri()).isNull()
    }

    @Test
    fun `restoreInstanceState rehydrates the URI a previous handler wrote out`() {
        val savedUri = Uri.parse("content://k9.provider/captured/IMG_42.jpg")
        val bundle = Bundle().apply {
            putParcelable(STATE_KEY_CAPTURED_IMAGE_URI, savedUri)
        }
        val handler = CameraCaptureHandler(fileWriter)

        handler.restoreInstanceState(bundle)

        assertThat(handler.getCapturedImageUri()).isEqualTo(savedUri)
    }

    @Test
    fun `saveInstanceState omits the URI when nothing has been captured`() {
        val handler = CameraCaptureHandler(fileWriter)
        val outState = Bundle()

        handler.saveInstanceState(outState)

        assertThat(outState.getParcelable<Uri>(STATE_KEY_CAPTURED_IMAGE_URI)).isNull()
    }
}
