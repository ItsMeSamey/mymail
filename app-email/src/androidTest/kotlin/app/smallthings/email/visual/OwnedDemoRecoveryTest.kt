package app.smallthings.email.visual

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.app.common.feature.account.AccountRemover
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.backend.BackendManager
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class OwnedDemoRecoveryTest {
    @Test
    fun removeExactAccountsFromInterruptedDraftFixture() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        val args = InstrumentationRegistry.getArguments()
        val primary = "d83fc615-8324-4078-9e68-a54263fa59fe"
        val secondary = "8e26ea34-13af-4fbc-a4a2-1aad95cccb79"
        check(args.getString("visualFixture") == "recover-c50-draft")
        check(args.getString("recoveryPrimaryId") == primary && args.getString("recoverySecondaryId") == secondary)
        val target = VisualFixtureAdapter.expectedPackage
        check(context.packageName == target && ins.context.packageName == "$target.tests")
        val pm = context.packageManager
        check(Process.myUid() == 11507 && context.applicationInfo.uid == 11507 && ins.context.applicationInfo.uid == 11508)
        check(pm.checkSignatures(target, "$target.tests") == PackageManager.SIGNATURE_MATCH)
        for (name in listOf(target, "$target.tests")) {
            check(pm.checkPermission(Manifest.permission.INTERNET, name) == PackageManager.PERMISSION_DENIED)
            check(Manifest.permission.INTERNET !in pm.getPackageInfo(name, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty())
        }
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val backends = koin.get<BackendManager>()
        val remover = koin.get<AccountRemover>()
        fun verify(expected: Set<String>) {
            ins.runOnMainSync {
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                check(Stage.values().filter { it != Stage.DESTROYED }.none { stage ->
                    monitor.getActivitiesInStage(stage).any { it.packageName == target }
                })
            }
            val accounts = manager.findAll()
            check(accounts.size == expected.size && accounts.map { it.id.toString() }.toSet() == expected)
            for (account in accounts) {
                val isPrimary = account.id.toString() == primary
                val name = if (isPrimary) "Visual Mail" else "Work Mail"
                val email = if (isPrimary) "preview@example.invalid" else "work@example.invalid"
                check(account.name == name && account.profile.name == name && account.email == email)
                check(account.identities.isNotEmpty() && account.identities.all { it.email == email })
                check(account.profile.avatar.avatarImageUri == null && account.oAuthState == null)
                check(account.incomingServerSettings.type == "demo" && account.outgoingServerSettings.type == "demo")
                check(account.automaticCheckIntervalMinutes == -1 && account.folderSyncMode == FolderMode.NONE &&
                    account.folderPushMode == FolderMode.NONE && !account.isNotifyNewMail && !account.isNotifySync)
                val backend = backends.getBackend(account.id)
                check(backend is DemoBackend && !backend.isPushCapable)
            }
        }
        verify(setOf(primary, secondary))
        val owned = manager.findAll().associateBy { it.id.toString() }
        remover.removeAccount(owned.getValue(secondary).id)
        verify(setOf(primary))
        remover.removeAccount(owned.getValue(primary).id)
        verify(emptySet())
        ins.sendStatus(0, Bundle().apply { putString("ownedDemoRecovery", "verified-two-removed-registry-empty") })
    }
}
