package app.smallthingz.bettermail

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import app.smallthingz.bettermail.mcp.Grant
import app.smallthingz.bettermail.mcp.McpTools
import app.smallthingz.bettermail.mcp.Pairing
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun MainActivity.connections() {
    lifecycleScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                Pairing.grants(applicationContext).sortedBy { it.label.lowercase() } to
                    McpTools.accounts(applicationContext)
            }
        }
        if (isFinishing || isDestroyed) return@launch
        val builder = MaterialAlertDialogBuilder(this@connections).setTitle("MCP connections")
        val (grants, accounts) = result.getOrElse {
            builder.setMessage("Could not load connections.").setPositiveButton("Close", null).show()
            return@launch
        }
        if (grants.isEmpty()) {
            builder.setMessage("No apps have access. To connect, request access from an MCP client and choose an account here in BetterMail.")
                .setPositiveButton("Close", null).show()
            return@launch
        }
        fun Grant.accountLabel() = accounts[account] ?: "Account unavailable"
        val rows = object : ArrayAdapter<Grant>(builder.context, android.R.layout.simple_list_item_2, grants) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val grant = grants[position]
                val view = convertView ?: LayoutInflater.from(context).inflate(android.R.layout.simple_list_item_2, parent, false)
                view.findViewById<TextView>(android.R.id.text1).text = grant.label.ifBlank { grant.packageName }
                view.findViewById<TextView>(android.R.id.text2).text = grant.accountLabel()
                return view
            }
        }
        builder.setAdapter(rows) { _, index ->
            val grant = grants[index]
            MaterialAlertDialogBuilder(this@connections)
                .setTitle("Revoke access?")
                .setMessage("${grant.packageName} will lose access to ${grant.accountLabel()}.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Revoke") { _, _ ->
                    lifecycleScope.launch {
                        val revoked = withContext(Dispatchers.IO) {
                            runCatching { Pairing.revoke(applicationContext, grant) }.getOrDefault(false)
                        }
                        if (!revoked) Toast.makeText(this@connections, "Could not revoke this connection.", Toast.LENGTH_LONG).show()
                        connections()
                    }
                }.show()
        }.setNegativeButton("Close", null).show()
    }
}
