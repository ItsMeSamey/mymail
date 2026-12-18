package app.smallthings.email.legacy.ui.managefolders

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import app.smallthings.email.android.R
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView

/** Android toolbar, saved state, and Back binding for both folder catalogs. */
internal class FolderCatalogSearch(private val managed: Boolean, private val changed: () -> Unit) {
    var query = ""
        private set
    private var expanded = false
    private var item: MenuItem? = null
    val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { item?.collapseActionView() }
    }

    fun restore(saved: Bundle?) {
        query = saved?.getString("folderQuery").orEmpty()
        expanded = saved?.getBoolean("folderSearchExpanded") == true
    }

    fun save(state: Bundle) {
        state.putString("folderQuery", query)
        state.putBoolean("folderSearchExpanded", expanded)
    }

    fun bind(menu: Menu, hint: CharSequence, postOn: () -> View, replay: () -> Boolean, current: () -> Boolean = { true }) {
        clear()
        val entry = menu.findItem(R.id.filter_folders)
        item = entry
        val field = entry.actionView as NativeSearchView
        if (!managed) field.maxWidth = Int.MAX_VALUE
        field.queryHint = hint
        field.setQuery(query, false)
        fun dispatch(event: Int, input: String = ""): Boolean {
            val admitted = (event == 1 || event == 2) && current()
            when (FolderRoleBackend.catalogSearch(event, managed, admitted)) {
                1 -> { expanded = true; back.isEnabled = true }
                2 -> { expanded = false; back.isEnabled = false; update("") }
                3 -> update(input)
            }
            return true
        }
        field.setOnQueryTextListener(object : NativeSearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String) = dispatch(2, newText)
            override fun onQueryTextSubmit(query: String) = dispatch(3, query)
        })
        entry.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = dispatch(0)
            override fun onMenuItemActionCollapse(item: MenuItem) = dispatch(1)
        })
        if (expanded) postOn().post { if (item === entry && replay()) entry.expandActionView() }
    }

    private fun update(value: String) {
        if (query == value) return
        query = value
        changed()
    }

    fun clear() {
        (item?.actionView as? NativeSearchView)?.setOnQueryTextListener(null)
        item?.setOnActionExpandListener(null)
        item = null
        back.isEnabled = false
    }
}
