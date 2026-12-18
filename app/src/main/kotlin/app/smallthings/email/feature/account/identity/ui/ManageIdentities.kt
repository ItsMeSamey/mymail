package app.smallthings.email.legacy.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu

class ManageIdentities : ChooseIdentity() {
    private var actionMenu: NativeMailMenu? = null

    override val hasIdentityActions: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.manage_identities_title)
    }

    override fun onIdentityClick(index: Int, identity: Identity) = editIdentity(index, identity)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.manage_identities_option, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.new_identity) return super.onOptionsItemSelected(item)
        if (!isFinishing) editIdentity()
        return true
    }

    private fun editIdentity(index: Int = -1, identity: Identity? = null) {
        startActivity(Intent(this, EditIdentity::class.java).apply {
            putExtra(EditIdentity.EXTRA_ACCOUNT, account.id.toString())
            if (identity != null) {
                putExtra(EditIdentity.EXTRA_IDENTITY, identity)
                putExtra(EditIdentity.EXTRA_IDENTITY_INDEX, index)
            }
        })
    }

    @SuppressLint("RestrictedApi") // Build a framework menu model for the shared native popup.
    override fun onIdentityActions(anchor: View, index: Int, identity: Identity): Boolean {
        actionMenu?.close()
        val menu = MenuBuilder(this)
        menuInflater.inflate(R.menu.manage_identities_context, menu)
        MailNativeLibrary.load()
        val enabled = orderV1(identities.size, index, PROJECT_MENU)
        orderItems.forEachIndexed { wire, id ->
            menu.findItem(id).isEnabled = enabled and (1 shl wire) != 0
        }
        for (position in 0 until menu.size()) {
            menu.getItem(position).setOnMenuItemClickListener { action ->
                if (!isFinishing && identities.getOrNull(index) == identity) {
                    if (action.itemId == R.id.edit) editIdentity(index, identity) else changeOrder(action.itemId, index)
                }
                true
            }
        }
        actionMenu = NativeMailMenu(anchor, menu).also { it.show() }
        return true
    }

    private fun changeOrder(action: Int, index: Int) {
        val wire = orderItems.indexOf(action)
        if (wire < 0) return
        val previous = identities
        val destination = orderV1(previous.size, index, wire)
        if (destination == KEEP) return
        val updated = previous.toMutableList()
        val identity = updated.removeAt(index)
        if (destination >= 0) updated.add(destination, identity)
        if (updated == previous) return
        val stored = accountManager.updateSync(account.id) { latest ->
            if (latest.identities == previous) latest.updateIdentities(updated) else latest
        }
        if (stored == null) finish() else showIdentities(stored)
    }

    override fun onStop() {
        actionMenu?.close()
        actionMenu = null
        super.onStop()
    }

    // For PROJECT_MENU, return the enabled bitset. Otherwise the result is the
    // final index, -1 for remove, or KEEP. No identity values cross this seam.
    private external fun orderV1(size: Int, index: Int, operation: Int): Int

    companion object {
        private const val PROJECT_MENU = 4
        private const val KEEP = -2
        private val orderItems = intArrayOf(R.id.up, R.id.down, R.id.top, R.id.remove)

        fun start(activity: Activity, accountUuid: String) {
            activity.startActivity(Intent(activity, ManageIdentities::class.java).putExtra(EXTRA_ACCOUNT, accountUuid))
        }
    }
}
