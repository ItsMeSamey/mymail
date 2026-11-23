package app.smallthings.email.core.ui.navigation

/** Registers retained Android View destinations and their completion callbacks. */
public interface Navigation<T : Route> {
    public fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (T) -> Unit,
    )
}
