package app.smallthings.email.readerbenchmark

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.core.app.CoreComponentFactory
import app.smallthings.email.android.EmailApp
import app.smallthings.email.visual.VisualLargeTextComponentFactory

/** The existing visual activity overrides also apply to the two benchmark arms. */
@SuppressLint("RestrictedApi")
class ReaderBenchmarkComponentFactory : CoreComponentFactory() {
    override fun instantiateApplication(cl: ClassLoader, className: String): Application =
        super.instantiateApplication(cl, className).also { application ->
            if (application is EmailApp) ReaderBenchmarkRuntime.observeApplication(application)
        }

    override fun instantiateActivity(cl: ClassLoader, className: String, intent: Intent?): Activity =
        VisualLargeTextComponentFactory().instantiateActivity(cl, className, intent)
}
