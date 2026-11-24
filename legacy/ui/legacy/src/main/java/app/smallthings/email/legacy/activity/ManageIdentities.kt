package app.smallthings.email.legacy.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.legacy.ui.R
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
        menu.findItem(R.id.up).isEnabled = index > 0
        menu.findItem(R.id.down).isEnabled = index < identities.lastIndex
        menu.findItem(R.id.top).isEnabled = index > 0
        menu.findItem(R.id.remove).isEnabled = identities.size > 1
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
        val updated = identities.toMutableList()
        when (action) {
            R.id.up -> if (index > 0) updated.add(index - 1, updated.removeAt(index))
            R.id.down -> if (index < updated.lastIndex) updated.add(index + 1, updated.removeAt(index))
            R.id.top -> if (index > 0) updated.add(0, updated.removeAt(index))
            R.id.remove -> if (updated.size > 1) updated.removeAt(index)
        }
        if (updated != identities) {
            val previous = identities
            val stored = accountManager.updateSync(account.id) { latest ->
                if (latest.identities == previous) latest.updateIdentities(updated) else latest
            }
            if (stored == null) finish() else showIdentities(stored)
        }
    }

    override fun onStop() {
        actionMenu?.close()
        actionMenu = null
        super.onStop()
    }

    companion object {
        fun start(activity: Activity, accountUuid: String) {
            activity.startActivity(Intent(activity, ManageIdentities::class.java).putExtra(EXTRA_ACCOUNT, accountUuid))
        }
    }
}
