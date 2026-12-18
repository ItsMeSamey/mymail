package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.legacy.ui.managefolders.ManageFoldersFragment
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartScreenCallback
import androidx.preference.PreferenceScreen
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.extensions.fragmentTransaction
import app.smallthings.email.legacy.ui.base.extensions.fragmentTransactionWithBackStack
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.logging.Log
import org.koin.androidx.viewmodel.ext.android.viewModel

private const val TAG = "AccountSettingsActivity"

class AccountSettingsActivity : BaseActivity(), OnPreferenceStartScreenCallback {
    private val accountViewModel: AccountSettingsViewModel by viewModel()
    private lateinit var accountId: AccountId
    private var startScreenKey: String? = null
    private var fragmentAdded = false
    private var sectionPushPending = false
    private var committedSection: Fragment? = null
    private var folderSeek: FolderSeek? = null
    private var folderReturn: ValueAnimator? = null

    private class FolderSeek(val folder: ManageFoldersFragment, val visible: View, val covered: View, val container: View) {
        val originalX = visible.translationX
        val originalAlpha = visible.alpha
        var progress = 0f
        var translationX = visible.translationX
        var alpha = visible.alpha
        var coveredX = covered.translationX
        var coveredAlpha = covered.alpha
        private val bounds = Rect()
        private val windowLocation = IntArray(2)
        private var containerX = 0
        private var containerY = 0
        private var viewportDirection = container.layoutDirection
        private var childDirection = visible.layoutDirection

        fun record(value: Float) {
            progress = value
            translationX = visible.translationX
            alpha = visible.alpha
            coveredX = covered.translationX
            coveredAlpha = covered.alpha
            bounds.set(visible.left, visible.top, visible.right, visible.bottom)
            viewportDirection = container.layoutDirection
            if (visible.isLayoutDirectionResolved) childDirection = visible.layoutDirection
            container.getLocationInWindow(windowLocation)
            containerX = windowLocation[0]
            containerY = windowLocation[1]
        }

        fun canDrawCovered(): Boolean {
            container.getLocationInWindow(windowLocation)
            return windowLocation[0] == containerX && windowLocation[1] == containerY &&
                viewportDirection == container.layoutDirection &&
                // Re-adding the folder clears its inherited RTL bits until the next layout.
                (!visible.isLayoutDirectionResolved || childDirection == visible.layoutDirection) &&
                bounds.left == 0 && bounds.top == 0 &&
                bounds.right == container.width && bounds.bottom == container.height &&
                visible.left == bounds.left && visible.top == bounds.top &&
                visible.right == bounds.right && visible.bottom == bounds.bottom &&
                covered.left == 0 && covered.top == 0 &&
                covered.width == container.width && covered.height == container.height
        }
    }

    private lateinit var accountSpinner: AccountSelectionSpinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_account_settings)

        accountSpinner = findViewById(R.id.accountSpinner)

        if (!decodeArguments()) {
            Log.d(TAG, "Invalid arguments")
            finish()
            return
        }

        committedSection = supportFragmentManager.findFragmentById(R.id.accountSettingsContainer)
        supportFragmentManager.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
            override fun onBackStackChanged() {
                sectionPushPending = false
            }

            override fun onBackStackChangeStarted(fragment: Fragment, pop: Boolean) {
                folderReturn?.end()
                if (!pop || fragment !is AccountSettingsFragment || !fragment.isHidden) return
                val folder = committedSection as? ManageFoldersFragment ?: return
                val visible = folder.view ?: return
                val covered = fragment.view ?: return
                val container = visible.parent as? View ?: return
                if (folder.isResumed && visible.isShown && container === covered.parent &&
                    visible.translationX == 0f && visible.alpha == 1f &&
                    fragment.preferenceScreen.key == AccountSettingsFragment.PREFERENCE_MAIN
                ) folderSeek = FolderSeek(folder, visible, covered, container)
            }

            override fun onBackStackChangeProgressed(backEvent: BackEventCompat) {
                folderSeek?.record(backEvent.progress)
            }

            override fun onBackStackChangeCancelled() {
                returnCancelledFolder()
            }

            override fun onBackStackChangeCommitted(fragment: Fragment, pop: Boolean) {
                retireFolderMotion()
                if (supportFragmentManager.findFragmentById(R.id.accountSettingsContainer) !== fragment) return
                val changedOwner = committedSection !== fragment
                committedSection = fragment
                if (!pop || fragment !is AccountSettingsFragment || !fragment.isAdded || fragment.isHidden ||
                    fragment.view == null || fragment.preferenceScreen.key != AccountSettingsFragment.PREFERENCE_MAIN
                ) return
                if (fragment.isResumed) {
                    // A restored older back-stack entry may already have resumed this overview for drawing.
                    if (changedOwner) {
                        fragment.activateVisibleSettings()
                        invalidateOptionsMenu()
                    }
                } else {
                    fragmentTransaction { setMaxLifecycle(fragment, Lifecycle.State.RESUMED) }
                }
            }
        })
        initializeActionBar()
        accountSpinner.setTitle(title)
        loadAccount()
    }

    private fun returnCancelledFolder() {
        val seek = folderSeek ?: return
        folderSeek = null
        val visible = seek.visible
        val covered = seek.covered
        // FragmentManager 1.9.1 can merge both rollback operations, end their seeked effects,
        // hide the overview and resume the folder with its last exit frame still painted.
        if (Build.VERSION.SDK_INT < 34 || seek.progress <= 0f || committedSection !== seek.folder || !seek.folder.isResumed ||
            supportFragmentManager.findFragmentById(R.id.accountSettingsContainer) !== seek.folder ||
            seek.folder.view !== visible || !visible.isAttachedToWindow || !visible.isShown ||
            visible.parent !== seek.container || covered.parent !== seek.container || covered.visibility != View.GONE ||
            visible.translationX != seek.translationX || visible.alpha != seek.alpha ||
            (visible.translationX == 0f && visible.alpha == 1f)
        ) return
        val container = seek.container
        val host = container.parent as? FrameLayout ?: return
        if (!seek.canDrawCovered()) {
            // A moved or resized viewport cannot present the two released layers. Retire this
            // captured generation while the original folder and its residual frame still own it.
            visible.translationX = seek.originalX
            visible.alpha = seek.originalAlpha
            return
        }
        val duration = resources.getInteger(R.integer.email_route_duration).toLong()
        val playTime = (seek.progress * duration).toLong().coerceIn(1, duration - 1)
        val releaseTime = playTime.toFloat() / duration
        val curve = AnimationUtils.loadInterpolator(this, android.R.interpolator.fast_out_slow_in)
        val releaseFraction = curve.getInterpolation(releaseTime)
        if (releaseFraction == 0f) return

        // Draw the retained overview into a passive sibling only while its release bounds still fit.
        val preview = object : View(this) {
            override fun onDraw(canvas: Canvas) = covered.draw(canvas)
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            translationX = seek.coveredX
            alpha = seek.coveredAlpha
            host.addView(this, host.indexOfChild(container), FrameLayout.LayoutParams(container.layoutParams))
        }
        val backTravel = resources.getDimension(R.dimen.email_route_back_travel)
        val returning = ValueAnimator.ofFloat(0f, 1f)
        val sizeChange = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (folderReturn === returning && (l != oldL || t != oldT || r != oldR || b != oldB)) returning.end()
        }
        container.addOnLayoutChangeListener(sizeChange)
        folderReturn = returning
        returning.duration = playTime
        // Traverse the same segment of the XML curve backwards, from the layers' actual release values.
        returning.setInterpolator { t -> 1f - curve.getInterpolation(releaseTime * (1f - t)) / releaseFraction }
        returning.addUpdateListener {
            if (folderReturn !== returning) return@addUpdateListener
            val t = it.animatedFraction
            visible.translationX = seek.translationX * (1f - t)
            visible.alpha = seek.alpha + (1f - seek.alpha) * t
            preview.translationX = seek.coveredX + (backTravel - seek.coveredX) * t
            preview.alpha = seek.coveredAlpha * (1f - t)
        }
        returning.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                container.removeOnLayoutChangeListener(sizeChange)
                host.removeView(preview)
                if (folderReturn === returning) folderReturn = null
            }
        })
        returning.start()
    }

    override fun onStart() {
        super.onStart()
        if (::accountSpinner.isInitialized) accountSpinner.setHostStarted(true)
    }

    private fun retireFolderMotion() {
        folderSeek = null
        folderReturn?.end()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) folderReturn?.end()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) folderReturn?.end()
        return super.dispatchKeyEvent(event)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        retireFolderMotion()
        super.onConfigurationChanged(newConfig)
    }

    override fun onPause() {
        retireFolderMotion()
        super.onPause()
    }

    override fun onStop() {
        if (::accountSpinner.isInitialized) accountSpinner.setHostStarted(false)
        super.onStop()
    }

    override fun onDestroy() {
        if (::accountSpinner.isInitialized) accountSpinner.close()
        super.onDestroy()
    }

    private fun initializeActionBar() {
        val actionBar = supportActionBar ?: throw RuntimeException("getSupportActionBar() == null")
        actionBar.setDisplayHomeAsUpEnabled(true)
        actionBar.setDisplayShowTitleEnabled(false)

        findViewById<NativeMailToolbar>(R.id.toolbar).setHeadingView(accountSpinner)
        accountSpinner.onAccountSelected = { selectedId ->
            onAccountSelected(selectedAccountUuid = selectedId.toString())
        }

        accountViewModel.accounts.observeNotNull(this) { accounts ->
            accountSpinner.setAccounts(accounts)
        }
    }

    private fun onAccountSelected(selectedAccountUuid: String) {
        if (selectedAccountUuid != accountId.toString() && !isFinishing) {
            start(this, selectedAccountUuid)
            finish()
        }
    }

    private fun decodeArguments(): Boolean {
        accountId = intent.getStringExtra(ARG_ACCOUNT_UUID)
            ?.let { AccountIdFactory.of(it) } ?: return false
        startScreenKey = intent.getStringExtra(ARG_START_SCREEN_KEY)
        return true
    }

    private fun loadAccount() {
        val accountData = accountViewModel.getAccount(accountId)
        accountData.value?.let { account ->
            accountSpinner.selection = account
            addAccountSettingsFragment()
        }
        accountData.observe(this) { account ->
            if (account == null) {
                Log.w(TAG, "Account with ID %s not found", accountId)
                finish()
                return@observe
            }

            accountSpinner.selection = account
            addAccountSettingsFragment()
        }
    }

    private fun addAccountSettingsFragment() {
        val needToAddFragment = supportFragmentManager.findFragmentById(R.id.accountSettingsContainer) == null
        if (needToAddFragment && !fragmentAdded) {
            fragmentAdded = true
            fragmentTransaction {
                add(
                    R.id.accountSettingsContainer,
                    createSettingsScreen(startScreenKey),
                )
            }
        }
    }

    private fun createSettingsScreen(key: String?): AccountSettingsFragment =
        if (key == AccountSettingsFragment.PREFERENCE_FOLDERS) {
            ManageFoldersFragment().apply {
                arguments = Bundle().apply { putString(ManageFoldersFragment.EXTRA_ACCOUNT, accountId.toString()) }
            }
        } else {
            AccountSettingsFragment.create(accountId.toString(), key)
        }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }

        return super.onOptionsItemSelected(item)
    }

    override fun onPreferenceStartScreen(
        caller: PreferenceFragmentCompat,
        preferenceScreen: PreferenceScreen,
    ): Boolean {
        showSettingsScreen(caller, preferenceScreen.key)
        return true
    }

    // A seek can make the incoming Fragment visible before its navigation transaction commits.
    internal fun ownsSection(fragment: Fragment) = committedSection == null || committedSection === fragment

    internal fun showSettingsScreen(caller: PreferenceFragmentCompat, key: String) {
        val manager = supportFragmentManager
        if (sectionPushPending || manager.isStateSaved || !ownsSection(caller) || !caller.isResumed || caller.isHidden ||
            manager.findFragmentById(R.id.accountSettingsContainer) !== caller
        ) return

        sectionPushPending = true
        val retainOverview = caller.preferenceScreen.key == AccountSettingsFragment.PREFERENCE_MAIN
        if (retainOverview) {
            // FragmentManager reverses operations in the back-stack entry when preview starts.
            // Keep the overview's menu, title and settings refresh inactive until Back commits.
            fragmentTransaction { setMaxLifecycle(caller, Lifecycle.State.STARTED) }
        }
        fragmentTransactionWithBackStack {
            setReorderingAllowed(true)
            if (retainOverview) {
                // Keep the actual overview holders and scroll position for Back. Only the foreground
                // section may own its menu, open an editor or handle input.
                hide(caller)
            } else {
                remove(caller)
            }
            add(R.id.accountSettingsContainer, createSettingsScreen(key))
        }
    }

    override fun setTitle(title: CharSequence) {
        super.setTitle(title)
        if (::accountSpinner.isInitialized) accountSpinner.setTitle(title)
    }

    companion object {
        private const val ARG_ACCOUNT_UUID = "accountUuid"
        private const val ARG_START_SCREEN_KEY = "startScreen"

        @JvmStatic
        @JvmOverloads
        fun start(context: Context, accountUuid: String, startScreenKey: String? = null) {
            context.startActivity(getIntent(context, accountUuid, startScreenKey))
        }

        internal fun getIntent(context: Context, accountUuid: String, startScreenKey: String? = null): Intent {
            return Intent(context, AccountSettingsActivity::class.java).apply {
                putExtra(ARG_ACCOUNT_UUID, accountUuid)
                startScreenKey?.let { putExtra(ARG_START_SCREEN_KEY, it) }
            }
        }

        @JvmStatic
        fun startCryptoSettings(context: Context, accountUuid: String) {
            start(context, accountUuid, AccountSettingsFragment.PREFERENCE_OPENPGP)
        }
    }
}
