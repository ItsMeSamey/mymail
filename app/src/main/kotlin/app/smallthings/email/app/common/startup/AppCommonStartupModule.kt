package app.smallthings.email.app.common.startup

import android.app.Activity
import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.settings.api.BackgroundAccountRemover
import app.smallthings.email.legacy.activity.MessageHomeActivity
import org.koin.core.module.Module
import org.koin.dsl.module

val appCommonStartupModule: Module = module {
    single<StartupRouter> { DefaultStartupRouter(get(), get()) }
}

interface StartupRouter {
    fun routeToNextScreen(activity: Activity)
}

class DefaultStartupRouter(
    private val accountManager: LegacyAccountManager,
    private val accountRemover: BackgroundAccountRemover,
) : StartupRouter {
    override fun routeToNextScreen(activity: Activity) {
        // Snapshot only after hydration succeeds. Never translate a failed load
        // to an empty list or resolve recovery IDs against a later cache revision.
        val accounts = accountManager.findAll().toList()
        val slots = IntArray(accounts.size) { if (accounts[it].isFinishedSetup) 1 else 0 }
        val plan = LaunchBackend.startup(slots)
        val count = plan.toInt()
        val destination = (plan ushr 32).toInt()
        check(destination in 0..1 && count in 0..slots.size)
        repeat(count) { index ->
            val account = accounts[slots[index]]
            accountRemover.resumeAccountRemovalAsync(account.id, account.removalId)
        }
        when (destination) {
            0 -> FeatureLauncherActivity.launch(activity, FeatureLauncherTarget.Onboarding)
            1 -> MessageHomeActivity.launch(activity)
        }
    }
}
