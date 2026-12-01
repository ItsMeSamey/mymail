package app.smallthings.email.compat.feature.migration.qrcode.ui

import android.os.Looper
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.QrCodeImageAnalysisProvider
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28])
class QrCodeScannerBindingTest : LegacyUiRobolectricTest() {
    @Test
    fun repeatedBindsReuseTheSameBackgroundAnalysisExecutor() {
        val useCases = QrCodeImageAnalysisProvider { _, _ -> }
        val first = useCases.getUseCases { true }.single() as ImageAnalysis
        val second = useCases.getUseCases { true }.single() as ImageAnalysis
        val executor = subscribedExecutor(first)

        assertThat(subscribedExecutor(second)).isSameInstanceAs(executor)
        val onMainThread = FutureTask { Looper.myLooper() === Looper.getMainLooper() }
        executor.execute(onMainThread)
        assertThat(onMainThread.get(5, TimeUnit.SECONDS)).isFalse()
    }

    @Test
    fun releasingABindingClearsItsAnalyzerAndUnbindsItsOwnUseCases() {
        loadKoinModules(module { single<AppLanguageManager> { mock() } })
        val activity = Robolectric.buildActivity(QrCodeScannerActivity::class.java).get()
        val camera = mock<ProcessCameraProvider>()
        val analysis = QrCodeImageAnalysisProvider { _, _ -> }.getUseCases { true }.single() as ImageAnalysis
        assertThat(ReflectionHelpers.getField<ImageAnalysis.Analyzer?>(analysis, "mSubscribedAnalyzer")).isNotNull()
        val binding = java.util.concurrent.atomic.AtomicBoolean(true)
        ReflectionHelpers.setField(activity, "cameraBinding", binding)
        ReflectionHelpers.setField(activity, "cameraProvider", camera)
        ReflectionHelpers.setField(activity, "cameraUseCases", listOf(analysis))

        ReflectionHelpers.callInstanceMethod<Unit>(activity, "releaseCamera")
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "releaseCamera")

        assertThat(ReflectionHelpers.getField<ImageAnalysis.Analyzer?>(analysis, "mSubscribedAnalyzer")).isNull()
        assertThat(binding.get()).isFalse()
        verify(camera).unbind(analysis)
    }

    private fun subscribedExecutor(analysis: ImageAnalysis): Executor =
        ReflectionHelpers.getField(analysis, "mSubscribedAnalyzerExecutor")
}
