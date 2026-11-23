package app.smallthings.email.feature.navigation.drawer.dropdown

import androidx.appcompat.app.AppCompatActivity
import android.widget.FrameLayout
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawer
import app.smallthings.email.feature.navigation.drawer.api.R
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.createMailDisplayAccountFolderId
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.NativeDrawerView
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerViewModel
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.component.KoinComponent

internal data class FolderDrawerState(
    val selectedAccountId: AccountId? = null,
    val selectedFolderId: String? = null,
)

@Suppress("LongParameterList")
class DropDownDrawer(
    override val parent: AppCompatActivity,
    private val openAccount: (accountId: AccountId) -> Unit,
    private val openFolder: (accountId: AccountId, folderId: Long) -> Unit,
    private val openUnifiedFolder: (role: FolderRole) -> Unit,
    private val openSettings: () -> Unit,
    private val openAddAccount: () -> Unit,
    createDrawerListener: () -> DrawerLayout.DrawerListener,
) : NavigationDrawer, KoinComponent {

    private val viewModel: DrawerViewModel = parent.getViewModel()
    private val drawer: DrawerLayout = parent.findViewById(R.id.navigation_drawer_layout)
    private val drawerContent: FrameLayout = parent.findViewById(R.id.navigation_drawer_content)

    private val drawerState = MutableStateFlow(FolderDrawerState())

    init {
        drawer.addDrawerListener(createDrawerListener())

        // Forward insets to the retained native drawer content.
        ViewCompat.setOnApplyWindowInsetsListener(drawer) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val inset = if (ViewCompat.getLayoutDirection(drawer) == android.view.View.LAYOUT_DIRECTION_RTL) cutout.right else cutout.left
            val width = (360 * parent.resources.displayMetrics.density).toInt() + inset
            if (drawerContent.layoutParams.width != width) {
                drawerContent.layoutParams = drawerContent.layoutParams.apply { this.width = width }
            }
            drawerContent.dispatchApplyWindowInsets(insets.toWindowInsets())
            insets
        }

        val content = NativeDrawerView(parent, viewModel::event)
        drawerContent.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        parent.lifecycleScope.launch {
            parent.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect { content.render(it) } }
                launch {
                    drawerState.map { it.selectedAccountId }.distinctUntilChanged().collect {
                        viewModel.event(DrawerContract.Event.SelectAccount(it))
                    }
                }
                launch {
                    drawerState.map { it.selectedFolderId }.distinctUntilChanged().collect {
                        viewModel.event(DrawerContract.Event.SelectFolder(it))
                    }
                }
                launch {
                    viewModel.effect.collect { effect ->
                        when (effect) {
                            is DrawerContract.Effect.OpenAccount -> openAccount(effect.accountId)
                            is DrawerContract.Effect.OpenFolder -> openFolder(effect.accountId, effect.folderId)
                            is DrawerContract.Effect.OpenUnifiedFolder -> openUnifiedFolder(effect.role)
                            DrawerContract.Effect.OpenSettings -> openSettings()
                            DrawerContract.Effect.OpenAddAccount -> openAddAccount()
                            DrawerContract.Effect.CloseDrawer -> close()
                        }
                    }
                }
            }
        }
    }

    override val isOpen: Boolean
        get() = drawer.isDrawerOpen(GravityCompat.START)

    override fun selectAccount(accountId: AccountId) {
        drawerState.update {
            it.copy(selectedAccountId = accountId)
        }
    }

    override fun selectFolder(accountId: AccountId, folderId: Long) {
        drawerState.update {
            it.copy(
                selectedAccountId = accountId,
                selectedFolderId = createMailDisplayAccountFolderId(accountId, folderId),
            )
        }
    }

    override fun selectUnifiedFolder(role: FolderRole) {
        drawerState.update {
            it.copy(
                selectedAccountId = UnifiedAccountId,
                selectedFolderId = UnifiedDisplayFolder.idOf(role),
            )
        }
    }

    override fun deselect() {
        drawerState.update {
            it.copy(
                selectedFolderId = null,
            )
        }
    }

    override fun open() {
        drawer.openDrawer(GravityCompat.START)
    }

    override fun close() {
        drawer.closeDrawer(GravityCompat.START)
    }

    override fun lock() {
        drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
    }

    override fun unlock() {
        drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
    }
}
