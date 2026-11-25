package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.feature.onboarding.permissions.R
import app.smallthings.email.compat.feature.onboarding.permissions.ui.OnboardingPermissionsTestTags
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.UiPermissionState
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsScreen
import app.smallthings.email.core.common.provider.BrandNameProvider
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativePermissionRow

@RunWith(AndroidJUnit4::class)
class PermissionsRendererCaptureTest {
    @Test
    fun capturePermissionStates() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "synthetic-renderer")
        check(args.getString("visualFixture") == "onboarding-permissions")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        IsolatedVisualDisplay.runIfRequested {
            val capture = WindowCapture(instrumentation) { VisualFixtureAdapter.assertEmptyFixture(context) }
            val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(context.packageName, "app.smallthings.email.visual.VisualFixtureActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as FragmentActivity
            val model = object : PermissionsContract.ViewModel {
                override val state = MutableStateFlow(PermissionsContract.State(
                    isLoading = false, contactsPermissionState = UiPermissionState.Denied,
                    notificationsPermissionState = UiPermissionState.Denied, isNotificationsPermissionVisible = true,
                ))
                override val effect = MutableSharedFlow<PermissionsContract.Effect>()

                override suspend fun collectEffects(onEffect: (PermissionsContract.Effect) -> Unit) {
                    effect.collect { onEffect(it) }
                }

                override fun event(event: PermissionsContract.Event) {
                    check(event == PermissionsContract.Event.LoadPermissionState)
                }
            }
            try {
                capture.onMain {
                    val brand = object : BrandNameProvider { override val brandName = "Email" }
                    activity.setContentView(PermissionsScreen(activity, activity, model, brand) { error("Unexpected navigation") })
                }
                fun captureState(id: String, status: Int, actionable: Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 5_000
                    while (SystemClock.uptimeMillis() < deadline) {
                        val ready = capture.onMain {
                            val root = activity.window.decorView as ViewGroup
                            val rows = root.descendants.filterIsInstance<NativePermissionRow>().filter { it.isShown }.toList()
                            val next = root.findViewWithTag<android.view.View>(OnboardingPermissionsTestTags.TEST_TAG_BTN_PERMISSIONS_NEXT)
                            val skip = root.findViewWithTag<android.view.View>(OnboardingPermissionsTestTags.TEST_TAG_BTN_PERMISSIONS_SKIP)
                            root.hasWindowFocus() && next?.isShown == !actionable && skip?.isShown == actionable &&
                                rows.size == 2 && rows.all {
                                it.isLaidOut && it.isClickable == actionable && it.stateDescription == activity.getString(status)
                            }
                        }
                        if (ready) {
                            capture.captureActivity(activity, id)
                            return
                        }
                        SystemClock.sleep(40)
                    }
                    error("Permission rows did not display the expected state for $id")
                }
                captureState("onboarding-permissions", R.string.onboarding_permissions_status_not_allowed, true)
                capture.onMain {
                    model.state.value = model.state.value.copy(
                        contactsPermissionState = UiPermissionState.Granted,
                        notificationsPermissionState = UiPermissionState.Granted, isNextButtonVisible = true,
                    )
                }
                captureState("onboarding-permissions-granted", R.string.onboarding_permissions_status_allowed, false)
            } finally {
                capture.onMain { activity.finish() }
            }
        }
    }
}
