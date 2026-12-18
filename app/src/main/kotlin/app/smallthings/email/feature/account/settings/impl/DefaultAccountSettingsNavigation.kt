package app.smallthings.email.feature.account.settings.impl

import android.view.View
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute.CompositionSettings
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute.GeneralSettings
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute.ManageIdentities
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.search.SearchSettingsScreen

internal class DefaultAccountSettingsNavigation(
    private val avatarEditor: AccountAvatarEditor,
) : AccountSettingsNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (AccountSettingsRoute) -> Unit,
    ) {
        for ((path, page) in routes) {
            when (page) {
                "overview" -> navGraphBuilder.registerCommand(path, onFinish, ::GeneralSettings)
                "compose" -> navGraphBuilder.registerCommand(path, onFinish, ::CompositionSettings)
                "identities" -> navGraphBuilder.registerCommand(path, onFinish, ::ManageIdentities)
                "general", "reading", "search" -> navGraphBuilder.register(path, listOf("accountId")) { scope ->
                    val id = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId")))
                    when (page) {
                        "general" -> GeneralSettingsScreen(
                            scope.context, scope.lifecycleOwner, scope.viewModelStoreOwner, id, onBack, avatarEditor = avatarEditor,
                        )
                        "reading" -> ReadingMailSettingsScreen(scope.context, scope.lifecycleOwner, scope.viewModelStoreOwner, id, onBack)
                        else -> SearchSettingsScreen(scope.context, scope.lifecycleOwner, scope.viewModelStoreOwner, id, onBack)
                    }
                }
                else -> error("Unknown account route")
            }
        }
    }

    private fun NativeRouteRegistry.registerCommand(
        basePath: String,
        onFinish: (AccountSettingsRoute) -> Unit,
        destination: (String) -> AccountSettingsRoute,
    ) {
        register(basePath, listOf("accountId")) { scope ->
            val route = destination(requireNotNull(scope.arguments.getString("accountId")))
            val view = View(scope.context)
            scope.lifecycleOwner.lifecycle.addObserver(object : LifecycleEventObserver {
                private var forwarded = false

                override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                    if (event != Lifecycle.Event.ON_RESUME) return
                    view.post {
                        if (!forwarded && view.isAttachedToWindow &&
                            source.lifecycle.currentState == Lifecycle.State.RESUMED
                        ) {
                            forwarded = true
                            source.lifecycle.removeObserver(this)
                            onFinish(route)
                        }
                    }
                }
            })
            view
        }
    }
}

private val routes = SettingsSearchNative.accountV1(4).lineSequence().filter { it.isNotEmpty() }.map {
    val (path, page) = it.split('\t')
    path to page
}.toList().also { check(it.size == 9) }
