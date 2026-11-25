package app.smallthings.email.compat.core.android.common.camera

import app.smallthings.email.compat.core.android.common.camera.io.CaptureImageFileWriter
import org.koin.dsl.module

internal val cameraModule = module {
    single { CaptureImageFileWriter(context = get()) }
    factory<CameraCaptureHandler> {
        CameraCaptureHandler(
            captureImageFileWriter = get(),
        )
    }
}
