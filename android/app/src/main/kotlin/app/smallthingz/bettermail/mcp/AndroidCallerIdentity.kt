package app.smallthingz.bettermail.mcp

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserManager
import java.security.MessageDigest

internal data class AndroidCallerIdentity(
    val uid: Int,
    val packageName: String,
    val firstInstallTime: Long,
    val signerHashes: List<String>,
    val label: String,
) {
    val key: String get() = "$uid:$packageName:$firstInstallTime:${signerHashes.joinToString("+")}"
}

/** Never derives authority from a request label, package argument, or MCP metadata. */
internal class AndroidCallerIdentityResolver(context: Context) {
    private val context = context.applicationContext
    private val packages = this.context.packageManager
    private val users = this.context.getSystemService(UserManager::class.java)

    @Suppress("DEPRECATION")
    fun resolve(uid: Int): AndroidCallerIdentity? {
        if (users?.isUserUnlocked != true || uid == Process.myUid()) return null
        val packageName = packages.getPackagesForUid(uid)?.singleOrNull() ?: return null
        return try {
            val info = packages.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val application = info.applicationInfo ?: return null
            if (application.uid != uid || info.sharedUserId != null || !application.enabled) return null
            val signers = info.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: return null
            val hashes = signers.map { signer ->
                MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
            }.sorted()
            AndroidCallerIdentity(uid, packageName, info.firstInstallTime, hashes, packages.getApplicationLabel(application).toString().take(80).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT })
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun isCurrent(identity: AndroidCallerIdentity): Boolean = resolve(identity.uid)?.key == identity.key
}
