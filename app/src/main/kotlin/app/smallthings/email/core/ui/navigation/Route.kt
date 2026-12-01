package app.smallthings.email.core.ui.navigation

/**
 * A Route represents a destination in the app.
 *
 * It is used to navigate to a specific screen using native View navigation
 * and deep links.
 *
 * @see Navigation
 */
public interface Route {
    public val basePath: String

    /**
     * The route to navigate to this screen.
     */
    public fun route(): String
}
