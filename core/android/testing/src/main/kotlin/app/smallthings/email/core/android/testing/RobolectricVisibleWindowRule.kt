package app.smallthings.email.core.android.testing

import org.junit.rules.ExternalResource

/**
 * Lets Robolectric's legacy window manager expose real window visibility to lifecycle tests.
 * The property is scoped to the whole test, including its Activity setup and cleanup.
 */
class RobolectricVisibleWindowRule : ExternalResource() {
    private var previousValue: String? = null

    override fun before() {
        previousValue = System.getProperty(PROPERTY)
        System.setProperty(PROPERTY, "true")
    }

    override fun after() {
        val previous = previousValue
        if (previous == null) {
            System.clearProperty(PROPERTY)
        } else {
            System.setProperty(PROPERTY, previous)
        }
    }

    private companion object {
        const val PROPERTY = "robolectric.areWindowsMarkedVisible"
    }
}
