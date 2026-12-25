package app.smallthings.email.legacy.ui.settings.general

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.core.animation.doOnEnd
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartScreenCallback
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.preference.PreferenceScreen
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.extensions.fragmentTransaction
import app.smallthings.email.legacy.ui.base.extensions.fragmentTransactionWithBackStack
import app.smallthings.email.legacy.ui.base.extensions.withSettingsRouteMotion
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.feature.mcp.api.McpSettingsNavigation
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.preference.LiveSettings
import org.koin.android.ext.android.inject

class GeneralSettingsActivity : BaseActivity(), OnPreferenceStartScreenCallback {
    private lateinit var searchView: NativeSearchView
    private lateinit var searchMenuItem: MenuItem
    internal var settingsSearchQuery: String = ""
        private set
    // settings_session::search_navigation wire. The view and animation stay Android-owned.
    private enum class SearchOp { Boot, Bind, Expand, Collapse, FragmentPop, Retired, Result, Rollback, Closed }
    private enum class SearchAction { None, Reject, Accept, Replay, PushSearch, PopSearch, Close,
        CollapseEditor, Finish, ConnectedApps, ReplaceResult, PushResult }
    private var searchPhase = 0
    private val homeSearchPending get() = searchPhase and 2 != 0

    private fun searchStep(op: SearchOp, first: Boolean = false, second: Boolean = false, third: Boolean = false): SearchAction {
        val facts = (if (first) 1 else 0) + (if (second) 2 else 0) + (if (third) 4 else 0)
        val plan = SettingsSearchNative.navigationV1(searchPhase, op.ordinal, facts)
        searchPhase = plan and 7
        return SearchAction.entries[plan ushr 3]
    }

    private class SearchSeek(val view: View) {
        var progress = 0f
        var x = view.translationX
        var alpha = view.alpha
    }

    private var seekingSearch: SearchSeek? = null
    private var searchReturn: ObjectAnimator? = null
    private val featureFlagProvider: FeatureFlagProvider by inject()
    private val mcpSettingsNavigation: McpSettingsNavigation by inject()
    private val history by lazy { SettingsSearchHistory(this) }
    private val searchIndex by lazy {
        var fontsDisabled = false
        featureFlagProvider.provide(GeneratedFeatureFlagKey.DISABLE_FONT_SIZE_CONFIG).onEnabled { fontsDisabled = true }
        SettingsSearchIndex(this, BuildConfig.FEATURE_DEBUG, fontsDisabled)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.FEATURE_DEBUG && intent.getStringExtra(EXTRA_ROOT_KEY) == DEBUG_ROOT_KEY) {
            finish()
            return
        }
        settingsSearchQuery = savedInstanceState?.getString(KEY_SEARCH_QUERY).orEmpty()
        searchStep(SearchOp.Boot, savedInstanceState?.getBoolean(KEY_HOME_SEARCH_PENDING)
            ?: intent.getBooleanExtra(EXTRA_OPEN_SEARCH, false),
            savedInstanceState?.getBoolean(KEY_SEARCH_ENABLED) == true, savedInstanceState != null)
        setLayout(R.layout.general_settings)
        findViewById<NativeMailToolbar>(R.id.toolbar).apply {
            allowTitleWrapping()
            // Back goes to the IME first, then the search fragment or the system at the root.
            isBackInvokedCallbackEnabled = false
        }
        requireNotNull(supportActionBar).setDisplayHomeAsUpEnabled(true)
        supportFragmentManager.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
            override fun onBackStackChanged() = Unit

            override fun onBackStackChangeStarted(fragment: Fragment, pop: Boolean) {
                searchReturn?.end()
                if (pop && fragment is SettingsSearchFragment && fragment.isResumed) {
                    val view = fragment.view ?: return
                    if (view.isShown && view.translationX == 0f && view.alpha == 1f) seekingSearch = SearchSeek(view)
                }
            }

            override fun onBackStackChangeProgressed(backEvent: BackEventCompat) {
                val seek = seekingSearch ?: return
                seek.progress = backEvent.progress
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
                    seek.view.translationX = 0f
                    seek.view.alpha = 1f
                }
                seek.x = seek.view.translationX
                seek.alpha = seek.view.alpha
            }

            override fun onBackStackChangeCancelled() {
                val seek = seekingSearch ?: return
                seekingSearch = null
                val view = seek.view
                val search = searchFragment() ?: return
                if (seek.progress <= 0f || search.view !== view || !search.isResumed || !view.isAttachedToWindow ||
                    !view.isShown || view.translationX != seek.x || view.alpha != seek.alpha ||
                    (view.translationX == 0f && view.alpha == 1f)
                ) return
                // FragmentManager can restore the Search view while leaving the sampled exit pose on it.
                val returning = ObjectAnimator.ofPropertyValuesHolder(
                    view,
                    PropertyValuesHolder.ofFloat(View.TRANSLATION_X, view.translationX, 0f),
                    PropertyValuesHolder.ofFloat(View.ALPHA, view.alpha, 1f),
                )
                searchReturn = returning
                returning.duration = (resources.getInteger(R.integer.email_route_duration) * seek.progress).toLong()
                returning.doOnEnd { if (searchReturn === returning) searchReturn = null }
                returning.start()
            }

            override fun onBackStackChangeCommitted(fragment: Fragment, pop: Boolean) {
                seekingSearch = null
                if (pop && fragment is SettingsSearchFragment && fragment.isRemoving &&
                    searchStep(SearchOp.FragmentPop, ::searchMenuItem.isInitialized && searchMenuItem.isActionViewExpanded) ==
                        SearchAction.CollapseEditor) {
                    retireSearchAction { searchMenuItem.collapseActionView() }
                }
            }
        })
        if (savedInstanceState == null) {
            fragmentTransaction {
                if (homeSearchPending) {
                    add(R.id.generalSettingsContainer, SettingsSearchFragment(), SEARCH_TAG)
                } else {
                    add(R.id.generalSettingsContainer, GeneralSettingsFragment.create(intent.getStringExtra(EXTRA_ROOT_KEY)))
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_SEARCH_QUERY, settingsSearchQuery)
        outState.putBoolean(KEY_SEARCH_ENABLED, searchFragment() != null)
        outState.putBoolean(KEY_HOME_SEARCH_PENDING, homeSearchPending)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.general_settings_option, menu)
        if (::searchView.isInitialized) searchView.setOnQueryTextListener(null)
        searchMenuItem = menu.findItem(R.id.search)
        searchView = searchMenuItem.actionView as NativeSearchView
        searchView.queryHint = getString(R.string.search_action)
        searchView.setOnQueryTextListener(object : NativeSearchView.OnQueryTextListener {
            // Results follow edits. Let the toolbar dismiss the keyboard after a nonempty submit.
            override fun onQueryTextSubmit(query: String) = false
            override fun onQueryTextChange(query: String): Boolean {
                settingsSearchQuery = query
                searchFragment()?.refresh()
                return true
            }
        })
        searchMenuItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = searchMenuAction(SearchOp.Expand)
            override fun onMenuItemActionCollapse(item: MenuItem) = searchMenuAction(SearchOp.Collapse)
        })
        if (searchStep(SearchOp.Bind, searchFragment() != null) == SearchAction.Replay) {
            Handler(Looper.getMainLooper()).post {
                if (!isFinishing && !supportFragmentManager.isStateSaved) {
                    val query = settingsSearchQuery
                    searchMenuItem.expandActionView()
                    searchView.setQuery(query, false)
                    searchFragment()?.refresh()
                }
            }
        }
        return true
    }

    private fun searchFragment(): SettingsSearchFragment? =
        supportFragmentManager.findFragmentByTag(SEARCH_TAG) as? SettingsSearchFragment

    private fun searchMenuAction(op: SearchOp): Boolean {
        val saved = supportFragmentManager.isStateSaved
        val action = searchStep(op, saved, !saved && searchFragment() != null)
        when (action) {
            SearchAction.Reject -> return false
            SearchAction.PushSearch -> {
                supportFragmentManager.beginTransaction().withSettingsRouteMotion()
                    .replace(R.id.generalSettingsContainer, SettingsSearchFragment(), SEARCH_TAG)
                    .addToBackStack(SEARCH_TAG).commit()
                supportFragmentManager.executePendingTransactions()
            }
            SearchAction.PopSearch -> retireSearchAction {
                supportFragmentManager.popBackStackImmediate(SEARCH_TAG, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            }
            else -> Unit
        }
        if ((action == SearchAction.PopSearch || action == SearchAction.Close) &&
            searchStep(SearchOp.Closed) == SearchAction.Finish) finish()
        return true
    }

    // Android callbacks can reenter before the platform pops or collapses.
    private inline fun retireSearchAction(action: () -> Unit) {
        try { action() } finally { searchStep(SearchOp.Retired) }
    }

    internal fun searchSettings(query: String): List<SettingsSearchEntry> = searchIndex.search(query)

    internal fun visibleSearchHistory(): List<String> = history.read().filter {
        // A restored history term never makes an unavailable debug preference navigable.
        BuildConfig.FEATURE_DEBUG || searchIndex.search(it).isNotEmpty()
    }

    internal fun useSearchHistory(query: String) = searchView.setQuery(query, false)

    internal fun clearSearchHistory() {
        history.clear()
        searchFragment()?.refresh()
    }

    internal fun openSettingsSearchResult(key: String, screen: String?) {
        val result = searchIndex.find(key, screen) ?: return
        if (!BuildConfig.FEATURE_DEBUG && (result.screen == DEBUG_ROOT_KEY || result.key in DEBUG_PREFERENCE_KEYS)) return
        if (supportFragmentManager.isStateSaved) return
        history.remember(settingsSearchQuery)
        val action = searchStep(SearchOp.Result, result.key == SettingsSearchIndex.CONNECTED_APPS)
        if (action == SearchAction.ConnectedApps) {
            mcpSettingsNavigation.open(this)
            return
        }
        val replaceHomeSearch = action == SearchAction.ReplaceResult
        if (!searchMenuItem.collapseActionView()) {
            searchStep(SearchOp.Rollback, replaceHomeSearch)
            return
        }
        val fragment = GeneralSettingsFragment.create(result.screen)
        val callback = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentViewCreated(manager: FragmentManager, created: Fragment, view: View, state: Bundle?) {
                if (created !== fragment) return
                manager.unregisterFragmentLifecycleCallbacks(this)
                revealSearchResult(fragment, result.key)
            }
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(callback, false)
        if (replaceHomeSearch) {
            fragmentTransaction { replace(R.id.generalSettingsContainer, fragment) }
        } else {
            fragmentTransactionWithBackStack("Search result") {
                replace(R.id.generalSettingsContainer, fragment)
            }
        }
    }

    private fun revealSearchResult(fragment: PreferenceFragmentCompat, key: String) {
        val result = fragment.findPreference<Preference>(key) ?: return
        val preference = if (result.isVisible) {
            result
        } else {
            // Keep hidden dependent settings searchable and focus the toggle that reveals them.
            val dependency = result.dependency ?: return
            fragment.findPreference<Preference>(dependency) ?: return
        }
        val list = fragment.listView
        val adapter = list.adapter as? PreferencePositionCallback ?: return
        val position = adapter.getPreferenceAdapterPosition(preference)
        if (position < 0) return
        list.scrollToPosition(position)
        list.post {
            val root = list.findViewHolderForAdapterPosition(position)?.itemView ?: return@post
            fun focusable(view: View): View? {
                if (view.isFocusable) return view
                if (view is ViewGroup) for (index in 0 until view.childCount) {
                    focusable(view.getChildAt(index))?.let { return it }
                }
                return null
            }
            focusable(root)?.let { target ->
                target.requestFocus()
                if (target is org.smallthingz.ui.SettingsActionRow) {
                    target.isSelected = true
                    target.postDelayed({ target.isSelected = false }, 1200L)
                }
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    internal fun openStorageCategory(category: StorageCategory, group: StorageItem? = null): Boolean {
        if (supportFragmentManager.isStateSaved) return false
        fragmentTransactionWithBackStack {
            replace(R.id.generalSettingsContainer, StorageCategoryFragment.create(category, group))
        }
        return true
    }

    override fun onPreferenceStartScreen(caller: PreferenceFragmentCompat, preferenceScreen: PreferenceScreen): Boolean {
        if (!BuildConfig.FEATURE_DEBUG && preferenceScreen.key == DEBUG_ROOT_KEY) return true
        fragmentTransactionWithBackStack {
            replace(R.id.generalSettingsContainer, GeneralSettingsFragment.create(preferenceScreen.key))
        }
        return true
    }

    override fun onPause() {
        searchReturn?.end()
        seekingSearch = null
        super.onPause()
    }

    override fun onDestroy() {
        if (::searchView.isInitialized) searchView.setOnQueryTextListener(null)
        super.onDestroy()
    }

    companion object {
        internal const val DEBUG_ROOT_KEY = "debug_preferences"
        internal val DEBUG_PREFERENCE_KEYS get() = LiveSettings.debugKeys
        private const val SEARCH_TAG = "settings_search"
        private const val KEY_SEARCH_QUERY = "search_query"
        private const val KEY_SEARCH_ENABLED = "search_enabled"
        private const val KEY_HOME_SEARCH_PENDING = "home_search_pending"
        private const val EXTRA_OPEN_SEARCH = "open_search"
        private const val EXTRA_ROOT_KEY = "preference_root"

        fun getIntent(context: Context, rootKey: String? = null): Intent =
            Intent(context, GeneralSettingsActivity::class.java).putExtra(EXTRA_ROOT_KEY, rootKey)

        fun getSearchIntent(context: Context): Intent = getIntent(context).putExtra(EXTRA_OPEN_SEARCH, true)

        fun start(context: Context) { context.startActivity(getIntent(context)) }
    }
}
