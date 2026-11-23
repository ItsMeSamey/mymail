package app.smallthings.email.core.ui.navigation

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryOwner

/** The arguments and lifetime of a single retained screen. */
public class NativeRouteScope internal constructor(
    public val context: Context,
    public val lifecycleOwner: LifecycleOwner,
    public val viewModelStoreOwner: ViewModelStoreOwner,
    public val savedStateRegistryOwner: SavedStateRegistryOwner,
    public val arguments: Bundle,
    public val route: String,
    public val pathSegments: List<String>,
    private val onNavigate: (String) -> Unit,
    private val onBack: () -> Unit,
) {
    public fun navigate(route: String): Unit = onNavigate(route)
    public fun navigate(route: Route): Unit = onNavigate(route.route())
    public fun back(): Unit = onBack()
}

/** Deep-link matching uses complete URI segments, never a textual prefix alone. */
public class NativeRouteRegistry {
    internal data class Destination(
        val baseUri: Uri,
        val argumentNames: List<String>,
        val content: (NativeRouteScope) -> View,
    )
    internal data class Match(
        val destination: Destination,
        val arguments: Bundle,
        val pathSegments: List<String>,
    )
    private val destinations: MutableList<Destination> = mutableListOf()

    public fun register(
        basePath: String,
        argumentNames: List<String> = emptyList(),
        content: (NativeRouteScope) -> View,
    ) {
        require(basePath.isNotBlank()) { "A destination requires a route." }
        val uri = Uri.parse(basePath)
        require(destinations.none { it.baseUri == uri }) { "Duplicate destination: $basePath" }
        require(argumentNames.distinct().size == argumentNames.size) { "Duplicate argument names." }
        destinations += Destination(uri, argumentNames.toList(), content)
    }

    /** Tests availability without constructing a screen or invoking its content callback. */
    public fun canResolve(route: String): Boolean = try {
        resolve(route)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    internal fun resolve(route: String): Match {
        val uri = Uri.parse(route)
        val candidates = destinations.filter { destination ->
            val base = destination.baseUri
            base.scheme == uri.scheme && base.authority == uri.authority &&
                uri.pathSegments.take(base.pathSegments.size) == base.pathSegments &&
                uri.pathSegments.size >= base.pathSegments.size + destination.argumentNames.size
        }
        val destination = candidates.maxByOrNull { it.baseUri.pathSegments.size }
            ?: throw IllegalArgumentException("No native destination matches the supplied route.")
        val tail = uri.pathSegments.drop(destination.baseUri.pathSegments.size)
        val arguments = Bundle()
        uri.queryParameterNames.forEach { name ->
            arguments.putString(name, uri.getQueryParameter(name))
            arguments.putStringArrayList("__query_$name", ArrayList(uri.getQueryParameters(name)))
        }
        destination.argumentNames.forEachIndexed { index, name -> arguments.putString(name, tail[index]) }
        return Match(destination, arguments, tail)
    }
}
