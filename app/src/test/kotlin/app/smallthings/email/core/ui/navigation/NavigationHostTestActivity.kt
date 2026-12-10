package app.smallthings.email.core.ui.navigation

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

/** Ordinary model deliberately has no SavedStateHandle or test-owned retention mechanism. */
class NavigationDraftViewModel : ViewModel() {
    var draft: String = ""
    var navigationSent: Boolean = false
    var clearCount: Int = 0
        private set

    override fun onCleared() { clearCount++ }
}

/** ActivityController.recreate drives actual saved-state and nonconfiguration instance handoff. */
class NavigationHostTestActivity : ComponentActivity() {
    lateinit var host: NativeNavigationHost
        private set
    lateinit var wizardBack: () -> Unit
        private set
    var nestedHost: NativeNavigationHost? = null
        private set
    val models = mutableMapOf<String, NavigationDraftViewModel>()
    val editors = mutableMapOf<String, EditText>()
    val owners = mutableMapOf<String, LifecycleOwner>()
    var terminalFactoryCalls: Int = 0
        private set
    var terminalActions: Int = 0
        private set
    var rootFinishCount: Int = 0
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        val routes = NativeRouteRegistry().apply {
            register(FORM) { scope ->
                draftEditor(scope, FORM).also {
                    val model = models.getValue(FORM)
                    if (intent.getBooleanExtra(NAVIGATE_ON_START, false)) {
                        scope.lifecycleOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_START && !model.navigationSent) {
                                model.navigationSent = true
                                scope.navigate(DETAILS)
                            }
                        })
                    }
                }
            }
            register(DETAILS) { scope -> draftEditor(scope, DETAILS) }
            register(WIZARD) { scope -> createNestedHost(scope) }
            register(TERMINAL) { scope ->
                terminalFactoryCalls++
                scope.lifecycleOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_START) {
                        terminalActions++
                        scope.back()
                    }
                })
                View(scope.context)
            }
        }
        val deferred = intent.getBooleanExtra(DEFER_RESTORE, false)
        host = NativeNavigationHost(
            context = this,
            registry = routes,
            parentLifecycleOwner = this,
            startRoute = intent.getStringExtra(START_ROUTE) ?: FORM,
            onFinish = { rootFinishCount++ },
            restoredState = if (deferred) null else savedInstanceState?.getBundle(HOST_STATE),
        )
        host.id = HOST_VIEW_ID
        setContentView(host)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBundle(HOST_STATE, host.saveState())
        super.onSaveInstanceState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        if (intent.getBooleanExtra(DEFER_RESTORE, false)) {
            savedInstanceState.getBundle(HOST_STATE)?.let(host::restoreState)
        }
    }

    private fun createNestedHost(scope: NativeRouteScope): NativeNavigationHost {
        val registry = NativeRouteRegistry().apply {
            register(STEP_ONE) { child -> draftEditor(child, STEP_ONE) }
            register(STEP_TWO) { child -> draftEditor(child, STEP_TWO) }
        }
        val savedRegistry = scope.savedStateRegistryOwner.savedStateRegistry
        wizardBack = scope::back
        val nested = NativeNavigationHost(
            context = scope.context,
            registry = registry,
            parentLifecycleOwner = scope.lifecycleOwner,
            startRoute = STEP_ONE,
            onFinish = wizardBack,
            restoredState = savedRegistry.consumeRestoredStateForKey(NESTED_STATE),
        )
        savedRegistry.registerSavedStateProvider(NESTED_STATE) { nested.saveState() }
        nestedHost = nested
        return nested
    }

    private fun draftEditor(scope: NativeRouteScope, route: String): EditText {
        val model = ViewModelProvider(scope.viewModelStoreOwner)[NavigationDraftViewModel::class.java]
        models[route] = model
        owners[route] = scope.lifecycleOwner
        return EditText(scope.context).apply {
            id = EDITOR_VIEW_ID
            setText(model.draft)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(text: Editable?) { model.draft = text?.toString().orEmpty() }
            })
            editors[route] = this
        }
    }

    companion object {
        const val FORM = "app://navigation-test/form"
        const val DETAILS = "app://navigation-test/details"
        const val WIZARD = "app://navigation-test/wizard"
        const val STEP_ONE = "app://navigation-test/step-one"
        const val STEP_TWO = "app://navigation-test/step-two"
        const val TERMINAL = "app://navigation-test/terminal"
        const val START_ROUTE = "start_route"
        const val DEFER_RESTORE = "defer_restore"
        const val NAVIGATE_ON_START = "navigate_on_start"
        private const val HOST_STATE = "native_navigation"
        private const val NESTED_STATE = "nested_navigation"
        private const val HOST_VIEW_ID = 0x1f000001
        private const val EDITOR_VIEW_ID = 0x1f000002
    }
}
