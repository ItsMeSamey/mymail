package app.smallthings.email.visual

import android.app.Instrumentation
import android.os.Bundle
import android.os.Looper
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.inject.qualifier.InjectQualifier
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.context.GlobalContext
import org.koin.core.qualifier.named

object DeliveryReaderFlags {
    // At this catalog revision all defaults are true except the two flags enabled by email/delivery.
    private val expected = setOf(
        "archive_marks_as_read", "disable_font_size_config", "email_notification_default",
        "display_in_app_notifications", "use_notification_sender_for_system_notifications",
        "message_view_action_export_eml", "use_new_message_reader_css_styles", "push_enabled_on_inbox_by_default",
    )

    @JvmStatic
    fun verify(instrumentation: Instrumentation) {
        check(app.smallthings.email.android.BuildConfig.BUILD_TYPE == "benchmarkDelivery")
        check(Looper.myLooper() != Looper.getMainLooper())
        val koin = GlobalContext.get()
        check(koin.getOrNull<CatalogFeatureFlagProvider>(named(InjectQualifier.InMemory)) == null)
        val evaluator = koin.get<MultiFeatureFlagProviderEvaluator>()
        val state = evaluator.state
        runBlocking {
            withTimeout(5_000L) { state.first { it == CatalogFeatureFlagProvider.State.Resolved } }
        }
        val actual = GeneratedFeatureFlagKey.entries.associate { it.key to evaluator.provide(it) }
        check(actual.keys == expected && actual.values.all { it == FeatureFlagResult.Enabled })
        instrumentation.sendStatus(0, Bundle().apply {
            putString("readerPerfDeliveryFlags", actual.keys.sorted().joinToString(","))
            putString("readerPerfInMemoryProvider", "absent")
        })
    }
}
