package app.smallthingz.bettermail.mcp

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PairActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        val nonce = intent.action ?: return finish()
        val ticket = Pairing.review(nonce) ?: return finish()
        lifecycleScope.launch {
            val accounts = withContext(Dispatchers.IO) {
                runCatching { McpTools.accounts(applicationContext).toList() }.getOrDefault(emptyList())
            }
            if (isFinishing || Pairing.review(nonce) !== ticket) return@launch finish()
            if (accounts.isEmpty()) {
                Toast.makeText(this@PairActivity, "Sign in to BetterMail before connecting.", Toast.LENGTH_LONG).show()
                return@launch finish()
            }
            if (accounts.size == 1) confirm(nonce, ticket, accounts.single())
            else MaterialAlertDialogBuilder(this@PairActivity)
                .setTitle("Choose an account")
                .setItems(accounts.map { it.second }.toTypedArray()) { _, index -> confirm(nonce, ticket, accounts[index]) }
                .setNegativeButton("Cancel") { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
        }
    }

    private fun confirm(nonce: String, ticket: Ticket, account: Pair<String, String>) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Connect ${ticket.caller.packageName}?")
            .setMessage("Allow access to ${account.second}?\n\nThis app can read cached messages, folders, attachments and display settings, navigate BetterMail, start drafts and sync this account. It cannot send or delete mail.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Allow", null)
            .setOnDismissListener { finish() }
            .show()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val allow = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        allow.filterTouchesWhenObscured = true
        allow.setOnClickListener {
            allow.isEnabled = false
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        McpTools.accounts(applicationContext)[account.first] == account.second &&
                            Pairing.approve(applicationContext, nonce, account.first)
                    }.getOrDefault(false)
                }
                if (ok) setResult(RESULT_OK)
                else Toast.makeText(this@PairActivity, "Request expired. Try again.", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) intent.action?.let(Pairing::deny)
        super.onDestroy()
    }
}
