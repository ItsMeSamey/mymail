package app.smallthings.email.readerbenchmark

import android.app.Instrumentation
import android.app.UiAutomation

/** Main-thread return and UiAutomation connection for the ordinary reader measurement. */
internal class WindowCapture(
    private val instrumentation: Instrumentation,
    private val ownedSyntheticAccountIds: () -> List<String> = { emptyList() },
    private val assertFixturePrivacy: () -> Unit,
) {
    val automation: UiAutomation = checkNotNull(
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES),
    ) { "Window capture could not connect; existing accessibility services are left enabled." }

    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

}
