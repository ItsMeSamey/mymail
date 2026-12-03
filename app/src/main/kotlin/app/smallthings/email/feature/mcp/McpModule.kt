package app.smallthings.email.feature.mcp

import android.content.Context
import app.smallthings.email.feature.mcp.android.McpEndpoint
import app.smallthings.email.feature.mcp.api.McpAccountRemoval
import app.smallthings.email.feature.mcp.api.McpSettingsNavigation
import app.smallthings.email.feature.mcp.backend.LegacyMailBackend
import app.smallthings.email.feature.mcp.backend.MailBackend
import app.smallthings.email.feature.mcp.backend.MailMimeCodec
import app.smallthings.email.feature.mcp.runtime.McpApplicationTools
import app.smallthings.email.feature.mcp.runtime.McpHeldFolderTools
import app.smallthings.email.feature.mcp.runtime.McpRuntime
import app.smallthings.email.feature.mcp.ui.DefaultMcpSettingsNavigation
import app.smallthings.email.feature.mcp.ui.DefaultMcpUiController
import app.smallthings.email.feature.mcp.ui.McpLocalServices
import app.smallthings.email.feature.mcp.ui.McpUiController
import app.smallthings.email.legacy.ui.settings.general.LocalStorageManager
import app.smallthings.email.legacy.ui.settings.general.StorageUsageReader
import app.smallthings.email.legacy.view.ReaderImageStore
import org.koin.core.qualifier.named
import org.koin.dsl.module

val featureMcpModule = module {
    single {
        MailMimeCodec(attachmentCacheScope = get(named("AppCoroutineScope"))).also { codec ->
            get<Context>().applicationContext.registerComponentCallbacks(codec.attachmentSnapshots)
        }
    }
    single<MailBackend> {
        LegacyMailBackend(
            accountManager = get(),
            stores = get(),
            localStores = get(),
            controller = get(),
            codec = get(),
            folderCreators = get(),
        )
    }
    single {
        McpRuntime(
            context = get(),
            backend = get(),
            accounts = get(),
            storageUsage = StorageUsageReader(get(), get()) { ReaderImageStore.cacheDirectory(get<Context>()) },
            appStorageOverview = { ids -> get<LocalStorageManager>().readApprovedOverview(ids) },
            appTools = McpApplicationTools(get(), get(), McpHeldFolderTools(get(), get())),
            // Resolve only after construction, when the runtime reports a local state change.
            notifyLocalChange = { get<McpUiController>().refresh() },
        )
    }
    single<McpEndpoint> { get<McpRuntime>() }
    single<McpAccountRemoval> { get<McpRuntime>() }
    single<McpLocalServices> { get<McpRuntime>() }
    single<McpUiController> { DefaultMcpUiController(services = get()) }
    single<McpSettingsNavigation> { DefaultMcpSettingsNavigation() }
}
