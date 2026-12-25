package app.smallthings.email.core.ui.navigation

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.util.SparseArray
import android.view.View
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SAVED_STATE_REGISTRY_OWNER_KEY
import androidx.lifecycle.SavedStateViewModelFactory
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.enableSavedStateHandles
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.UUID

/** A retained View back stack with lifecycle and saved-state owners per screen. */
public class NativeNavigationHost(
    context: Context,
    private val registry: NativeRouteRegistry,
    private val parentLifecycleOwner: LifecycleOwner,
    startRoute: String,
    private val onFinish: () -> Unit,
    restoredState: Bundle? = null,
    private val systemHandlesRootBack: Boolean = false,
) : FrameLayout(context), AutoCloseable {
    private class RetainedStores : ViewModel() {
        private val hosts = mutableMapOf<String, MutableMap<String, ViewModelStore>>()
        fun obtain(host: String, entry: String): ViewModelStore =
            hosts.getOrPut(host) { mutableMapOf() }.getOrPut(entry) { ViewModelStore() }
        fun release(host: String, entry: String) {
            hosts[host]?.remove(entry)?.clear()
            if (hosts[host]?.isEmpty() == true) hosts.remove(host)
        }
        fun releaseHost(host: String) { hosts.remove(host)?.values?.forEach(ViewModelStore::clear) }
        override fun onCleared() {
            hosts.values.flatMap { it.values }.forEach(ViewModelStore::clear)
            hosts.clear()
        }
    }
    private class ScreenOwner(
        context: Context,
        arguments: Bundle,
        restoredState: Bundle?,
        override val viewModelStore: ViewModelStore,
    ) : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner, HasDefaultViewModelProviderFactory {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = lifecycleRegistry
        var retainingStores: Boolean = false
            private set
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
        override val defaultViewModelProviderFactory: ViewModelProvider.Factory =
            SavedStateViewModelFactory(context.applicationContext as? Application, this, arguments)
        override val defaultViewModelCreationExtras: CreationExtras = MutableCreationExtras().apply {
            set(SAVED_STATE_REGISTRY_OWNER_KEY, this@ScreenOwner)
            set(VIEW_MODEL_STORE_OWNER_KEY, this@ScreenOwner)
            set(DEFAULT_ARGS_KEY, arguments)
            (context.applicationContext as? Application)?.let {
                set(ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY, it)
            }
        }
        init {
            controller.performAttach()
            enableSavedStateHandles()
            controller.performRestore(restoredState)
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
        fun moveTo(state: Lifecycle.State) {
            if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) lifecycleRegistry.currentState = state
        }
        fun save(): Bundle = Bundle().also(controller::performSave)
        fun destroy(retainStore: Boolean = false) {
            retainingStores = retainStore
            moveTo(Lifecycle.State.DESTROYED)
            if (!retainStore) viewModelStore.clear()
        }
    }
    private class Entry(val route: String, val key: String, val owner: ScreenOwner, val view: View) {
        var hasDrawnWhileAttached = false
    }
    private val parentStoreOwner = parentLifecycleOwner as? ViewModelStoreOwner ?: context.findActivity()
    private val retainedStores = parentStoreOwner?.let { owner ->
        ViewModelProvider(owner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = RetainedStores() as T
        })[RetainedStores::class.java]
    } ?: RetainedStores()
    private var hostKey = restoredState?.getString("hostKey") ?: UUID.randomUUID().toString()
    private val entries = mutableListOf<Entry>()
    private var closed = false
    private val routeMotion = NativeRouteMotion()
    private var showPrevious = false
    private val backCallback = RouteBackCallback()

    private inner class RouteBackCallback : OnBackPressedCallback(false) {
        private var preview: Entry? = null
        private var retired = false
        private var initialX = 0f
        private var lastX = 0f

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            clearPreview()
            routeMotion.finish()
            retired = false
            preview = entries.lastOrNull()
            initialX = preview?.view?.translationX ?: 0f
            lastX = initialX
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            val active = preview ?: return
            if (active !== entries.lastOrNull()) {
                retirePreview()
                return
            }
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
            val progress = backEvent.progress.coerceIn(0f, 1f)
            showPrevious = progress > 0f && entries.getOrNull(entries.lastIndex - 1)?.hasDrawnWhileAttached == true
            val direction = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1
            lastX = initialX + direction * 32f * resources.displayMetrics.density * progress
            active.view.translationX = lastX
            invalidate()
        }

        fun retirePreview() {
            if (preview != null) retired = true
            clearPreview()
        }

        private fun clearPreview() {
            preview?.view?.let { if (it.translationX == lastX) it.translationX = initialX }
            preview = null
            showPrevious = false
            invalidate()
        }

        override fun handleOnBackCancelled() {
            clearPreview()
            retired = false
        }

        override fun handleOnBackPressed() {
            val fromGesture = preview != null
            val deliver = !retired && (!fromGesture || preview === entries.lastOrNull())
            handleOnBackCancelled()
            if (deliver) {
                if (entries.size > 1) popToSize(entries.size - 1, animate = !fromGesture && canAnimateRoute())
                else onFinish()
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        // The retained destination paints without reattaching its form or enabling its collectors.
        if (showPrevious && entries.size > 1) {
            val previous = entries[entries.lastIndex - 1].view
            val current = entries.last().view
            if (current.width > 0 && current.height > 0) {
                if (previous.width != current.width || previous.height != current.height || previous.isLayoutRequested) {
                    previous.measure(MeasureSpec.makeMeasureSpec(current.width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(current.height, MeasureSpec.EXACTLY))
                    previous.layout(0, 0, current.width, current.height)
                }
                val save = canvas.save()
                try {
                    canvas.translate(current.left.toFloat(), current.top.toFloat())
                    canvas.clipRect(0, 0, current.width, current.height)
                    previous.draw(canvas)
                } finally { canvas.restoreToCount(save) }
            }
        }
        super.dispatchDraw(canvas)
        entries.lastOrNull()?.let { entry ->
            if (entry.view.isAttachedToWindow && entry.view.isShown && entry.view.width > 0 && entry.view.height > 0) {
                entry.hasDrawnWhileAttached = true
            }
        }
    }
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
            backCallback.retirePreview()
            routeMotion.finish()
        }
        if (event == Lifecycle.Event.ON_DESTROY) close() else updateLifecycles()
    }

    init {
        if (restoredState == null) navigate(startRoute) else {
            restoreState(restoredState)
            if (entries.isEmpty()) navigate(startRoute)
        }
        parentLifecycleOwner.lifecycle.addObserver(lifecycleObserver)
    }

    public val currentRoute: String? get() = entries.lastOrNull()?.route
    public val backStackSize: Int get() = entries.size

    public fun navigate(route: Route): Unit = navigate(route.route())

    public fun navigate(route: String, popUpTo: String? = null, inclusive: Boolean = false) {
        check(!closed) { "Navigation host is closed." }
        backCallback.retirePreview()
        val entry = createEntry(route, null)
        val animate = entries.isNotEmpty() && canAnimateRoute()
        routeMotion.finish()
        entries.lastOrNull()?.owner?.moveTo(Lifecycle.State.CREATED)
        removeAllViews()
        if (popUpTo != null) {
            val index = entries.indexOfLast { it.route == popUpTo }
            if (index >= 0) {
                val keep = if (inclusive) index else index + 1
                while (entries.size > keep) releaseEntry(entries.removeAt(entries.lastIndex))
            }
        }
        entries += entry
        addView(entry.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (animate) routeMotion.enter(entry.view, forward = true, layoutDirection = layoutDirection)
        updateLifecycles()
    }

    public fun popBackStack(): Boolean {
        if (closed || entries.size <= 1) return false
        popToSize(entries.size - 1)
        return true
    }

    public fun popBackStack(route: String, inclusive: Boolean = false): Boolean {
        val index = entries.indexOfLast { it.route == route }
        if (index < 0) return false
        val keep = if (inclusive) index else index + 1
        if (keep == 0 || keep >= entries.size) return false
        popToSize(keep)
        return true
    }

    private fun popToSize(keep: Int, animate: Boolean = canAnimateRoute()) {
        backCallback.retirePreview()
        routeMotion.finish()
        entries.last().owner.moveTo(Lifecycle.State.CREATED)
        removeAllViews()
        while (entries.size > keep) releaseEntry(entries.removeAt(entries.lastIndex))
        val destination = entries.last().view
        addView(destination, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (animate) routeMotion.enter(destination, forward = false, layoutDirection = layoutDirection)
        updateLifecycles()
    }

    public fun saveState(): Bundle = Bundle().apply {
        backCallback.retirePreview()
        routeMotion.finish()
        putString("hostKey", hostKey)
        putParcelableArrayList("entries", ArrayList(entries.map { entry ->
            Bundle().apply {
                putString("route", entry.route)
                putString("entryKey", entry.key)
                putInt("viewId", entry.view.id)
                putBundle("registry", entry.owner.save())
                val hierarchy = SparseArray<Parcelable>()
                entry.view.saveHierarchyState(hierarchy)
                putSparseParcelableArray("hierarchy", hierarchy)
            }
        }))
    }

    @Suppress("DEPRECATION")
    public fun restoreState(state: Bundle) {
        backCallback.retirePreview()
        check(!closed) { "Navigation host is closed." }
        routeMotion.finish()
        val restoredHostKey = state.getString("hostKey") ?: hostKey
        if (restoredHostKey != hostKey) {
            removeAllViews()
            entries.forEach { it.owner.destroy() }
            entries.clear()
            retainedStores.releaseHost(hostKey)
            hostKey = restoredHostKey
        }
        val saved = state.getParcelableArrayList<Bundle>("entries").orEmpty()
        val restored = mutableListOf<Entry>()
        try {
            saved.forEach { entry ->
                val route = requireNotNull(entry.getString("route")) { "Missing saved route." }
                restored += createEntry(route, entry)
            }
        } catch (error: Exception) {
            restored.forEach { releaseEntry(it) }
            throw error
        }
        removeAllViews()
        entries.forEach { previous ->
            releaseEntry(previous, retainStore = restored.any { it.key == previous.key })
        }
        entries.clear()
        entries.addAll(restored)
        entries.lastOrNull()?.let { addView(it.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        updateLifecycles()
    }

    @Suppress("DEPRECATION")
    private fun createEntry(route: String, saved: Bundle?): Entry {
        val match = registry.resolve(route)
        val entryKey = saved?.getString("entryKey") ?: UUID.randomUUID().toString()
        val owner = ScreenOwner(context, match.arguments, saved?.getBundle("registry"),
            retainedStores.obtain(hostKey, entryKey))
        try {
            // The view and its callbacks survive while covered. Only the current
            // started visit may issue a command, including while a factory is reentrant.
            var dispatching = false
            fun fromVisit(command: () -> Unit) {
                if (closed || dispatching || entries.lastOrNull()?.owner !== owner ||
                    !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
                dispatching = true
                try { command() } finally { dispatching = false }
            }
            val scope = NativeRouteScope(
                context, owner, owner, owner, match.arguments, route, match.pathSegments,
                onNavigate = { next -> fromVisit { navigate(next) } },
                onBack = { fromVisit { if (!popBackStack()) onFinish() } },
            )
            val view = match.destination.content(scope)
            require(view.parent == null) { "A destination must return an unattached View." }
            view.id = saved?.getInt("viewId", View.NO_ID)?.takeIf { it != View.NO_ID }
                ?: view.id.takeIf { it != View.NO_ID } ?: View.generateViewId()
            view.setViewTreeLifecycleOwner(owner)
            view.setViewTreeViewModelStoreOwner(owner)
            view.setViewTreeSavedStateRegistryOwner(owner)
            saved?.getSparseParcelableArray<Parcelable>("hierarchy")?.let(view::restoreHierarchyState)
            return Entry(route, entryKey, owner, view)
        } catch (error: Exception) {
            owner.destroy()
            retainedStores.release(hostKey, entryKey)
            throw error
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.findActivity()?.onBackPressedDispatcher?.addCallback(backCallback)
        updateLifecycles()
    }

    override fun onDetachedFromWindow() {
        backCallback.retirePreview()
        routeMotion.finish()
        entries.forEach { it.owner.moveTo(Lifecycle.State.CREATED) }
        backCallback.isEnabled = false
        backCallback.remove()
        super.onDetachedFromWindow()
    }

    private fun canAnimateRoute(): Boolean =
        isAttachedToWindow && parentLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun updateLifecycles() {
        if (closed) return
        val parentState = parentLifecycleOwner.lifecycle.currentState
        val activeState = if (!isAttachedToWindow || !parentState.isAtLeast(Lifecycle.State.STARTED)) {
            Lifecycle.State.CREATED
        } else parentState
        entries.toList().forEach { entry ->
            if (entry in entries) {
                entry.owner.moveTo(if (entry === entries.lastOrNull()) activeState else Lifecycle.State.CREATED)
            }
        }
        backCallback.isEnabled = isAttachedToWindow && parentState.isAtLeast(Lifecycle.State.STARTED) &&
            (entries.size > 1 || !systemHandlesRootBack)
    }

    override fun close() {
        if (closed) return
        closed = true
        backCallback.retirePreview()
        routeMotion.finish()
        backCallback.remove()
        parentLifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        removeAllViews()
        val retainStores = parentStoreOwner != null &&
            (context.findActivity()?.isChangingConfigurations == true ||
                (parentLifecycleOwner as? ScreenOwner)?.retainingStores == true)
        entries.forEach { releaseEntry(it, retainStore = retainStores) }
        entries.clear()
        if (!retainStores) retainedStores.releaseHost(hostKey)
    }

    private fun releaseEntry(entry: Entry, retainStore: Boolean = false) {
        entry.owner.destroy(retainStore)
        if (!retainStore) retainedStores.release(hostKey, entry.key)
    }

    private fun Context.findActivity(): ComponentActivity? = when (this) {
        is ComponentActivity -> this
        is ContextWrapper -> if (baseContext === this) null else baseContext.findActivity()
        else -> null
    }
}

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
