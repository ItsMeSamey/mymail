package app.smallthingz.bettermail

import kotlinx.coroutines.launch

import android.app.Application

import android.animation.ValueAnimator
import android.database.DataSetObserver
import android.os.Looper
import android.view.View
import android.view.MotionEvent
import android.view.InputDevice
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.email.NativeMessageItemView
import java.time.Duration

/** Real mounted app/native views with synthetic engine-unavailable data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class MailPresentationLifecycleTest {
    @Test fun unreadableVaultStartupKeepsPersistentRestoreActionAndOpaqueOriginal() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("bettermail.accounts",0)
        val opaque=android.util.Base64.encodeToString(ByteArray(32){(it+1).toByte()},android.util.Base64.NO_WRAP)
        assertTrue(prefs.edit().putString("vault",opaque).commit())
        val archive=app.noBackupFilesDir.resolve("credential-vault-recovery")
        assertFalse(archive.exists())
        try {
            mounted(accessibility = true) { owner ->
                assertMountedApplication(owner,app)
                val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while(owner.model.vaultUnavailable.value==null && System.nanoTime()<deadline) {
                    settle()
                    Thread.yield()
                }
                val failure=checkNotNull(owner.model.vaultUnavailable.value)
                assertTrue(owner.model.localVaultChecked.value)
                assertTrue(failure in listOf(VaultFailure.MISSING_KEY,VaultFailure.INVALID_KEY,VaultFailure.BAD_CIPHER))
                layout(owner)
                val shown=views(owner.window.decorView).filter{it.isShown}.toList()
                assertTrue(shown.filterIsInstance<smallthingz.ui.components.NativeText>()
                    .any{it.text.toString()==failure.notice})
                // Verify the actual rendered native empty-state button by its
                // accessibility label, not a source string or a mocked click.
                val buttons=shown.filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
                val restore=buttons.singleOrNull {
                    val node=it.createAccessibilityNodeInfo()
                    node?.text?.toString()=="Restore backup" || node?.contentDescription?.toString()=="Restore backup"
                }
                println("synthetic recovery public button facts: "+buttons.joinToString(transform=::publicButtonFacts))
                assertNotNull("visible native buttons: "+buttons.joinToString(transform=::publicButtonFacts),restore)
                val actualRestore=checkNotNull(restore)
                assertTrue(actualRestore.isEnabled)
                val semantic=checkNotNull(actualRestore.createAccessibilityNodeInfo())
                assertEquals("android.widget.Button",semantic.className.toString())
                assertTrue(semantic.isEnabled && semantic.isVisibleToUser && semantic.isClickable)
                assertTrue(semantic.actionList.any{it.id==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK})
                assertFalse(shown.filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>().any {
                    val node=it.createAccessibilityNodeInfo()
                    node?.text?.toString()=="Add account" || node?.contentDescription?.toString()=="Add account"
                })
                assertTrue(owner.model.accounts.value.isEmpty())
                assertEquals(opaque,prefs.getString("vault",null))
                assertFalse(archive.exists())
                // Exercise the exposed native accessibility action, not the
                // hidden label or structural view. The recovery consent must
                // open, but do not confirm or mutate any credential data.
                assertTrue(actualRestore.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,null))
                val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                try {
                    repeat(3){settle()}
                    assertTrue(dialog.isShowing)
                    val decor=checkNotNull(dialog.window).decorView
                    assertTrue(views(decor).filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
                        .any{it.label.getText()=="Choose backup"})
                } finally { dialog.dismiss();settle() }
                assertEquals(opaque,prefs.getString("vault",null))
                assertFalse(archive.exists())
            }
        } finally { prefs.edit().remove("vault").commit() }
    }

    @Test fun accountActionDoesNotFlashWhileActualLocalVaultProbeIsPending() {
        val app=RuntimeEnvironment.getApplication()
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val held=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            kotlinx.coroutines.withContext(MailEngine.worker) { entered.countDown();check(release.await(10,java.util.concurrent.TimeUnit.SECONDS)) }
        }
        try {
            assertTrue(entered.await(2,java.util.concurrent.TimeUnit.SECONDS))
            mounted(accessibility = true) { owner ->
                assertMountedApplication(owner,app)
                assertFalse(owner.model.localVaultChecked.value)
                fun visibleAccountAction(name:String)=views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>().any {
                    it.isShown && it.createAccessibilityNodeInfo()?.contentDescription?.toString()==name
                }
                assertFalse(visibleAccountAction("Add account"));assertFalse(visibleAccountAction("Restore backup"))
                assertFalse(views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
                    .any{it.isShown&&it.label.getText() in listOf("Add account","Restore backup")})
                assertTrue(views(owner.window.decorView).any{it.isShown&&it.contentDescription=="Checking saved accounts"})
                release.countDown()
                val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while(!owner.model.localVaultChecked.value&&System.nanoTime()<deadline){settle();Thread.yield()}
                assertTrue(owner.model.localVaultChecked.value);layout(owner)
                assertNull(owner.model.vaultUnavailable.value)
                val buttons=views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>().filter{it.isShown}.toList()
                println("synthetic checked public button facts: "+buttons.joinToString(transform=::publicButtonFacts))
                assertTrue("checked native buttons: "+buttons.joinToString(transform=::publicButtonFacts),visibleAccountAction("Add account"))
                assertFalse(views(owner.window.decorView).any{it.isShown&&it.contentDescription=="Checking saved accounts"})
            }
        } finally { release.countDown();kotlinx.coroutines.runBlocking { held.join() } }
    }

    @Test fun unavailableInitialRestoreLeavesMountedAddAccountActionResponsive() = mounted { owner ->
        val app=RuntimeEnvironment.getApplication()
        val permission=AndroidCenteralProvider.PERMISSION
        val hadPermission=app.checkSelfPermission(permission)==android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hadPermission) shadowOf(app).grantPermissions(permission)
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val calls=java.util.concurrent.atomic.AtomicInteger()
        val actual=java.util.concurrent.atomic.AtomicReference<com.smallthingz.mysync.client.Result<*>?>()
        fun await(predicate:()->Boolean) {
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while(!predicate() && System.nanoTime()<deadline) { settle(); Thread.yield() }
            assertTrue(predicate())
        }
        val prefs=app.getSharedPreferences("bettermail.accounts",0)
        assertFalse(prefs.contains("vault"))
        try {
            // The app's real initial-read model method; only its provider
            // callback is delayed so we can operate the mounted settings.
            val job=checkNotNull(owner.model.launchInitialRestore {
                calls.incrementAndGet();entered.countDown()
                check(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
                val call=com.smallthingz.mysync.client.MySyncClient.inspect(app,
                    com.smallthingz.mysync.client.ProviderTrust("app.itsmesamey.mysync",AutomaticCredentialRestore.SUITE_SIGNER),1_000)
                val result=call.completion.toCompletableFuture().get(5,java.util.concurrent.TimeUnit.SECONDS)
                actual.set(result)
                centeralRequire(result == com.smallthingz.mysync.client.Result.Unavailable)
                throw CenteralFailure(CenteralFailureKind.Unavailable)
            })
            await { entered.count==0L }
            assertSame(job,owner.model.launchInitialRestore { error("duplicate initial restore") })
            assertFalse(owner.model.busy.value)
            owner.settings();layout(owner)
            val row=views(owner.window.decorView).filterIsInstance<NativeSettingsRow>().single {
                it.isShown && it.titleView.text.toString()=="Add account"
            }
            assertTrue(row.isEnabled)
            assertTrue(row.performClick());layout(owner)
            assertEquals("settings-add-account",owner.model.route)
            assertFalse(owner.model.busy.value)
            assertFalse(job.isCompleted)
            release.countDown()
            await { job.isCompleted }
            assertEquals(1,calls.get())
            assertEquals(com.smallthingz.mysync.client.Result.Unavailable,actual.get())
            assertFalse(owner.model.busy.value)
            assertEquals("settings-add-account",owner.model.route)
            assertTrue(owner.model.accounts.value.isEmpty())
            assertFalse(prefs.contains("vault"))
            assertFalse(app.noBackupFilesDir.resolve("credential-vault-recovery").exists())
        } finally {
            release.countDown()
            if (!hadPermission) shadowOf(app).denyPermissions(permission)
        }
    }

    @Test fun realActivityForegroundResumeRetriesPreviouslyUnavailableInitialReadOnce() {
        val app=RuntimeEnvironment.getApplication()
        val permission=AndroidCenteralProvider.PERMISSION
        val hadPermission=app.checkSelfPermission(permission)==android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hadPermission) shadowOf(app).grantPermissions(permission)
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        fun await(predicate:()->Boolean) {
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while(!predicate() && System.nanoTime()<deadline) { settle(); Thread.yield() }
            assertTrue(predicate())
        }
        try {
            val owner=controller.get();layout(owner)
            assertMountedApplication(owner,app)
            assertFalse(MailEngine.available) // host, not a real JNI/phone startup
            assertNull(field<kotlinx.coroutines.Job?>(owner.model,"initialRestoreJob"))
            val actual=java.util.concurrent.atomic.AtomicReference<com.smallthingz.mysync.client.Result<*>?>()
            val first=checkNotNull(owner.model.launchInitialRestore {
                val call=com.smallthingz.mysync.client.MySyncClient.inspect(app,
                    com.smallthingz.mysync.client.ProviderTrust("app.itsmesamey.mysync",AutomaticCredentialRestore.SUITE_SIGNER),1_000)
                val result=call.completion.toCompletableFuture().get(5,java.util.concurrent.TimeUnit.SECONDS)
                actual.set(result)
                centeralRequire(result == com.smallthingz.mysync.client.Result.Unavailable)
                throw CenteralFailure(CenteralFailureKind.Unavailable)
            })
            await { first.isCompleted }
            assertEquals(com.smallthingz.mysync.client.Result.Unavailable,actual.get())
            assertSame(first,field<kotlinx.coroutines.Job?>(owner.model,"initialRestoreJob"))
            assertFalse(owner.model.busy.value)
            assertTrue(owner.model.accounts.value.isEmpty())
            // Do not allow the first synthetic failure's status to stand in
            // for evidence that the second real resume reached its provider.
            val status=app.getSharedPreferences("centeral-sync-status",0)
            assertEquals("Unavailable",status.getString("failure",null))
            assertTrue(status.edit().remove("failure").commit())
            assertFalse(status.contains("failure"))
            // Actual framework lifecycle on the same retained Activity/model;
            // no manually calling its observer, no repeating scheduled job.
            controller.pause().stop().restart().start().resume().visible()
            layout(owner)
            val second=checkNotNull(field<kotlinx.coroutines.Job?>(owner.model,"initialRestoreJob"))
            assertNotSame(first,second)
            await { second.isCompleted }
            assertSame(second,field<kotlinx.coroutines.Job?>(owner.model,"initialRestoreJob"))
            assertEquals("Unavailable",status.getString("failure",null))
            assertFalse(owner.model.busy.value)
            assertTrue(owner.model.accounts.value.isEmpty())
            assertFalse(app.getSharedPreferences("bettermail.accounts",0).contains("vault"))
            assertFalse(app.noBackupFilesDir.resolve("credential-vault-recovery").exists())
        } finally {
            controller.pause().stop().destroy()
            if (!hadPermission) shadowOf(app).denyPermissions(permission)
        }
    }

    @Test fun defaultAndSameEffectivePreferencesAreNotWritten() = mounted { owner ->
        val prefs = owner.mailSettings
        val stored = owner.getSharedPreferences("appearance", 0)
        assertFalse(stored.contains("preview")); assertFalse(stored.contains("font"))
        prefs.set("font", 100)
        prefs.set("left", prefs.left); prefs.set("right", prefs.right)
        assertFalse("same effective default", stored.contains("preview"))
        assertFalse(stored.contains("font")); assertFalse(stored.contains("left")); assertFalse(stored.contains("right"))
        prefs.set("lines", 2)
        assertFalse(stored.contains("lines"))
        stored.edit().putBoolean("preview", false).putInt("lines", 0).apply()
        assertEquals(2, prefs.previewLines)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun accountRowsOpenManualServerFormsWithoutPrefillingPasswords() = mounted { owner ->
        val host = "imap.example.invalid"
        val user = "fixture@example.invalid"
        val account = JSONObject().put("host", host).put("user", user)
            .put("smtp", JSONObject().put("host", "smtp.example.invalid").put("user", user))
        owner.model.javaClass.getDeclaredField("records").apply { isAccessible = true }.set(owner.model, listOf(account))
        owner.model.settingsIndex = 0
        MailAccountPreferences(owner, host, user).apply { refreshMinutes = 15; setProfile(initials = "AB") }
        account.getJSONObject("smtp").put("password", "synthetic")
        val settings = checkNotNull(owner.model.settingsAccount())
        assertTrue(settings.canKeepPassword("smtp.example.invalid", user))
        assertFalse(settings.canKeepPassword("elsewhere.invalid", user))
        assertFalse(settings.canKeepPassword("smtp.example.invalid", "other"))
        fun rows() = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .filter { it.isShown }.associateBy { it.titleView.text.toString() }
        fun fields() = views(owner.window.decorView).filterIsInstance<android.widget.EditText>().filter { it.isShown }.toList()
        fun value(label: String) = rows().getValue(label).valueView.text.toString()
        fun open(sending: Boolean) {
            owner.serverSettings(); layout(owner)
            assertTrue(rows().getValue(if (sending) "Outgoing server" else "Incoming server").performClick())
            layout(owner)
            assertEquals(if (sending) "outgoing-server" else "incoming-server", owner.model.route)
            assertEquals(if (sending) "SMTP" else "IMAP", value("Protocol"))
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        owner.serverSettings(); layout(owner)
        captureMailScreen(owner, "account")
        assertEquals("15 minutes", value("Auto-refresh"))
        for ((label, route) in listOf("Profile picture" to "profile", "Auto-refresh" to "auto-refresh")) {
            assertTrue(rows().getValue(label).performClick())
            layout(owner)
            assertEquals(route, owner.model.route)
            captureMailScreen(owner, route)
            owner.onBackPressedDispatcher.onBackPressed()
            layout(owner)
            assertEquals("servers", owner.model.route)
        }
        assertTrue(views(rows().getValue("Profile picture")).filterIsInstance<TextView>().any { it.text.toString() == "AB" })
        open(false)
        assertEquals(host, value("Server"))
        assertEquals(user, value("Username"))
        assertEquals("993", value("Port"))
        captureMailScreen(owner, "incoming")
        assertTrue(fields().isEmpty())
        assertTrue(rows().getValue("Change password").performClick())
        layout(owner)
        assertTrue(fields().single().text.isEmpty())
        open(true)
        assertEquals("465", value("Port"))
        captureMailScreen(owner, "outgoing")
        assertEquals(listOf("smtp.example.invalid", user, user), fields().map { it.text.toString() })
        assertTrue(rows().getValue("Change password").performClick())
        layout(owner)
        val editors = fields()
        assertEquals(listOf("smtp.example.invalid", user, user, ""), editors.map { it.text.toString() })
        editors.last().setText("synthetic replacement")
        editors.first().setText("elsewhere.invalid")
        assertTrue(editors.last().text.isEmpty())
        assertEquals("smtp.example.invalid", account.getJSONObject("smtp").getString("host"))
        open(true)
        fields().first().setText("different.invalid")
        layout(owner)
        assertEquals(4, fields().size)
        assertTrue(fields().last().text.isEmpty())

        account.put("refresh", JSONObject.NULL).put("host", "imap.gmail.com")
        assertFalse(owner.model.settingsCurrent(settings))
        owner.model.busy.value = true
        for (sending in listOf(false, true)) {
            open(sending)
            assertEquals(if (sending) "smtp.gmail.com" else "imap.gmail.com", value("Server"))
            assertEquals(if (sending) "587" else "993", value("Port"))
            assertEquals(if (sending) "STARTTLS" else "SSL/TLS", value("Connection security"))
            assertEquals("OAuth2", value("Authentication"))
            assertEquals(user, value("Username"))
            assertTrue(fields().isEmpty())
            assertEquals(0, owner.toolbar.menu.size())
            if (sending) assertFalse(views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeToggleRow>().any { it.isShown })
            else assertTrue("Folders" in rows())
            owner.onBackPressedDispatcher.onBackPressed(); layout(owner)
            assertEquals("servers", owner.model.route)
        }
    }

    @Test fun composerAutosavesLatestEditAndBackKeepsItsAttachments() = mounted { owner ->
        val account = JSONObject().put("host", "fixture.invalid").put("user", "fixture@example.invalid")
        owner.model.page.value = page().put("draftOwner", account)
        val requests = mutableListOf<JSONObject>()
        val firstSave = kotlinx.coroutines.CompletableDeferred<Unit>()
        val mirrored = mutableListOf<String>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "draft-sync") {
                mirrored += request.getString("draftId")
                JSONObject().put("draftSynced", true)
            } else {
                requests += JSONObject(request.toString())
                if (requests.size == 1) firstSave.await()
                JSONObject().put("durability", "synced").put("draft", JSONObject()
                    .put("id", "fixture").put("revision", requests.size))
            }
        }
        owner.model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(owner.model, store)
        val part = JSONObject().put("name","file.txt").put("size",1).put("data","YQ==")
        val editor = Composer(owner, JSONObject().put("attachments", JSONArray().put(part)).put("receipt", false))
        owner.editor = editor
        layout(owner)
        assertNotNull(owner.toolbar.menu.findItem(R.drawable.ic_attachment))
        assertFalse(views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .any { it.isShown && it.titleView.text.toString() == "Save draft" })
        assertFalse(views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeToggleRow>().any { it.isShown })
        val body = field<android.widget.EditText>(editor, "body")
        fun pauseTyping() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        body.setText("Initial")
        settle()
        assertTrue(requests.isEmpty())
        pauseTyping()
        assertEquals(1, requests.size)
        assertEquals("Initial", requests.single().getJSONObject("changes").getString("body"))
        assertTrue(body.isEnabled)
        body.setText("Intermediate")
        pauseTyping()
        body.setText("Latest")
        pauseTyping()
        assertEquals(1, requests.size)
        owner.onBackPressedDispatcher.onBackPressed()
        firstSave.complete(Unit)
        settle()
        assertNull(owner.editor)
        assertNull(owner.model.draft)
        assertEquals(2, requests.size)
        assertEquals(listOf("fixture"), mirrored)
        requests.forEachIndexed { index, request ->
            assertEquals("draft-save", request.getString("action"))
            assertTrue(request.getJSONObject("changes").getBoolean("receipt"))
            assertEquals("YQ==", request.getJSONObject("changes").getJSONArray("attachments").getJSONObject(0).getString("data"))
            if (index == 0) assertTrue(request.has("createToken"))
            else {
                assertEquals(index, request.getInt("revision"))
                assertEquals("fixture", request.getString("id"))
                assertEquals("Latest", request.getJSONObject("changes").getString("body"))
            }
        }
    }

    @Test fun stopQueuesEditsWhileBusyAndKeepsTheNewestAfterAFailedWrite() = mounted { owner ->
        val model = owner.model
        val account = JSONObject().put("host", "fixture.invalid").put("user", "fixture@example.invalid")
        model.page.value = page().put("draftOwner", account)
        val writes = mutableListOf<JSONObject>()
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            when (request.getString("action")) {
                "draft-save" -> {
                    writes += JSONObject(request.toString())
                    if (writes.size == 1) {
                        first.await()
                        JSONObject().put("error", "Local drafts unavailable")
                    } else JSONObject().put("durability", "synced")
                        .put("draft", JSONObject().put("id", "fixture").put("revision", 1))
                }
                else -> JSONObject().put("draftSynced", true)
            }
        }
        model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(model, store)
        val editor = Composer(owner, JSONObject())
        owner.editor = editor
        val body = field<android.widget.EditText>(editor, "body")
        model.busy.value = true
        body.setText("First")
        editor.persistOnStop()
        settle()
        assertTrue(writes.isEmpty())
        model.busy.value = false
        settle()
        assertEquals(1, writes.size)
        body.setText("Last before rotation")
        editor.persistOnStop()
        owner.editor = Composer(owner, checkNotNull(model.draft))
        first.complete(Unit)
        settle()
        assertEquals(2, writes.size)
        assertEquals(writes.first().getString("createToken"), writes.last().getString("createToken"))
        assertEquals("Last before rotation", writes.last().getJSONObject("changes").getString("body"))
        assertEquals("fixture", model.draft?.getJSONObject("localDraft")?.getString("id"))
        owner.onBackPressedDispatcher.onBackPressed()
        settle()
        assertNull(owner.editor)
        assertEquals(2, writes.size)
    }

    @Test fun failedBackSaveKeepsEditorAndRetriesWithSameToken() = mounted { owner ->
        val model = owner.model
        model.page.value = page().put("draftOwner", JSONObject().put("host", "fixture.invalid").put("user", "one"))
        val tokens = mutableListOf<String>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "draft-sync") JSONObject().put("draftSynced", true)
            else {
                tokens += request.getString("createToken")
                if (tokens.size == 1) JSONObject().put("error", "Local drafts unavailable")
                else JSONObject().put("durability", "synced")
                    .put("draft", JSONObject().put("id", "fixture").put("revision", 1))
            }
        }
        model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(model, store)
        val editor = Composer(owner, JSONObject())
        owner.editor = editor
        val body = field<android.widget.EditText>(editor, "body")
        body.setText("Keep me")
        owner.onBackPressedDispatcher.onBackPressed()
        settle()
        assertSame(editor, owner.editor)
        assertTrue(body.isEnabled)
        assertEquals("Keep me", model.draft?.getString("body"))
        owner.onBackPressedDispatcher.onBackPressed()
        settle()
        assertNull(owner.editor)
        assertEquals(2, tokens.size)
        assertEquals(tokens.first(), tokens.last())
    }

    @Test fun recreatedEditorWaitsForTheOriginalAttachmentAndBackSavesItOnce() = mounted { owner ->
        val model = owner.model
        model.page.value = page().put("draftOwner", JSONObject().put("host", "fixture.invalid").put("user", "one"))
        val pending = kotlinx.coroutines.CompletableDeferred<JSONObject?>()
        val writes = mutableListOf<JSONObject>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "draft-sync") JSONObject().put("draftSynced", true)
            else {
                writes += request.getJSONObject("changes")
                JSONObject().put("durability", "synced")
                    .put("draft", JSONObject().put("id", "fixture").put("revision", 1))
            }
        }
        model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(model, store)
        val first = Composer(owner, JSONObject())
        owner.editor = first
        first.persistOnStop()
        val fields = checkNotNull(model.draft)
        model.draftAttachment = fields.getString("localCreateToken") to pending
        first.onDestroy(owner)
        owner.editor = Composer(owner, fields)
        owner.onBackPressedDispatcher.onBackPressed()
        settle()
        assertNotNull(owner.editor)
        assertTrue(writes.isEmpty())
        pending.complete(JSONObject().put("name", "a.txt").put("size", 1).put("data", "YQ=="))
        settle()
        assertNull(owner.editor)
        assertNull(model.draftAttachment)
        val files = writes.single().getJSONArray("attachments")
        assertEquals(1, files.length())
        assertEquals("YQ==", files.getJSONObject(0).getString("data"))
    }

    @Test fun configuredSendStartsOnePreflightAndKeepsEditsIfItFails() = mounted { owner ->
        val model = owner.model
        model.page.value = page().put("signedIn", "one@fixture.invalid")
            .put("draftOwner", JSONObject().put("host", "fixture.invalid").put("user", "one"))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val writes = mutableListOf<JSONObject>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            writes += request.getJSONObject("changes")
            gate.await()
            JSONObject().put("error", "Local drafts unavailable")
        }
        model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(model, store)
        val editor = Composer(owner, JSONObject().put("to", "recipient@fixture.invalid").put("subject", "Test"))
        owner.editor = editor
        val body = field<android.widget.EditText>(editor, "body")
        body.setText("**Keep**")
        val confirm = editor.javaClass.getDeclaredMethod("confirm").apply { isAccessible = true }
        repeat(2) { confirm.invoke(editor) }
        settle()
        assertNull(field<MailSheet?>(editor, "popup"))
        assertTrue(writes.single().getBoolean("receipt"))
        assertEquals("**Keep**", writes.single().getString("body"))
        gate.complete(Unit)
        settle()
        assertSame(editor, owner.editor)
        assertTrue(body.isEnabled)
        assertEquals("**Keep**", body.text.toString())
    }

    @Test fun acceptedSendWaitsForWorkerAndRemovesTheDraftOnce() = mounted { owner ->
        val model = owner.model
        model.page.value = page().put("draftOwner", JSONObject().put("host", "fixture.invalid").put("user", "one"))
        val deletes = mutableListOf<String>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "draft-delete") deletes += request.getString("id")
            JSONObject().put("deleted", true)
        }
        model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(model, store)
        val receipt = JSONObject().put("id", "accepted").put("revision", 2).put("uncertain", true)
        model.busy.value = true
        val editor = Composer(owner, JSONObject().put("localDraft", receipt).put("uncertain", true))
        owner.editor = editor
        editor.completeSend()
        editor.completeSend()
        settle()
        assertTrue(deletes.isEmpty())
        assertSame(editor, owner.editor)
        model.busy.value = false
        settle()
        assertEquals(listOf("accepted"), deletes)
        assertNull(owner.editor)
        assertNull(model.draft)
    }

    @Test fun backLeavesUntouchedDraftAloneAndDeletesOnlyAfterClearing() = mounted { owner ->
        val account = JSONObject().put("host", "fixture.invalid").put("user", "fixture@example.invalid")
        owner.model.page.value = page().put("draftOwner", account)
        val requests = mutableListOf<JSONObject>()
        val store: suspend (JSONObject) -> JSONObject = { request ->
            if (request.optString("action") != "draft-sync") requests += request
            JSONObject().put("deleted", true)
        }
        owner.model.javaClass.getDeclaredField("draftCall").apply { isAccessible = true }.set(owner.model, store)
        fun saved() = JSONObject().put("body", "Original").put("localDraft",
            JSONObject().put("id", "existing").put("revision", 7))
        fun back() {
            owner.onBackPressedDispatcher.onBackPressed()
            settle()
            assertNull(owner.editor)
            assertNull(owner.model.draft)
        }
        for (initial in listOf(JSONObject(), saved(), JSONObject().put("subject","Re: Original"))) {
            owner.editor = Composer(owner, initial)
            back()
        }
        owner.editor = Composer(owner, JSONObject())
        field<android.widget.EditText>(owner.editor!!, "body").apply { setText("text"); setText(" ") }
        back()
        assertTrue(requests.isEmpty())
        owner.editor = Composer(owner, saved())
        field<android.widget.EditText>(owner.editor!!, "body").setText("")
        back()
        assertEquals("draft-delete", requests.single().getString("action"))
        assertEquals("existing", requests.single().getString("id"))
        assertEquals(7, requests.single().getInt("revision"))
    }

    @Test fun draftsFolderShowsOfflineEditsAlongsideOtherProviderMessages() = mounted { owner ->
        val account = JSONObject().put("host", "fixture.invalid").put("user", "one@fixture.invalid")
        owner.model.javaClass.getDeclaredField("records").apply { isAccessible = true }.set(owner.model, listOf(account))
        owner.model.settingsIndex = 0
        val view = page().put("draftOwner", account)
        view.getJSONArray("folders").getJSONObject(0).put("key", "Borradores")
            .put("name","Borradores").put("unifiedFolder", "drafts")
        val provider = view.getJSONArray("rows").getJSONObject(0).put("key","imap:11:17")
        owner.model.page.value = view
        layout(owner)
        val entry = SavedDraft("fixture.invalid" to "one@fixture.invalid",
            JSONObject().put("id","local").put("revision",2).put("updated",System.currentTimeMillis())
                .put("subject","Pending edit").put("to","someone@fixture.invalid")
                .put("providerFolder","Borradores").put("providerKey","imap:11:17").put("providerSynced",false))
        val local = entry.copy(item = JSONObject().put("id","other").put("subject", "Offline only")
            .put("updated",System.currentTimeMillis()))
        val drafts = field<DraftFolder>(owner,"drafts")
        drafts.javaClass.getDeclaredField("entries").apply { isAccessible = true }.set(drafts,listOf(entry,local))
        owner.mailbox()
        layout(owner)
        val list = views(owner.window.decorView).filterIsInstance<ListView>().single { it.isShown }
        assertEquals(41, list.count)
        assertSame(entry.item, list.getItemAtPosition(0))
        assertSame(local.item, list.getItemAtPosition(1))
        assertTrue(list.getItemIdAtPosition(0) < 0)
        assertTrue((2 until list.count).none { list.getItemAtPosition(it) === provider })
        assertTrue(views(list).filterIsInstance<NativeSettingsRow>().any { it.titleView.text.toString() == "Pending edit" })
        owner.serverSettings()
        layout(owner)
        assertFalse(views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .any { it.isShown && it.titleView.text.toString() == "Recover drafts" })
    }

    @Test fun providerDraftCopyIsBoundToTheOriginalAndCannotAdoptSenderOrRevision() {
        val account = JSONObject().put("host","fixture.invalid").put("user","first")
        val view = page(reading = true).put("draftOwner",account)
            .put("original",JSONObject().put("id",10).put("size",100))
        assertNull(ProviderDraft.capture(view))
        view.getJSONArray("folders").getJSONObject(0).put("unifiedFolder","drafts").put("key","Drafts")
        view.getJSONArray("rows").getJSONObject(0).put("key","imap:11:17")
        val source = requireNotNull(ProviderDraft.capture(view))
        val request = source.request()
        assertEquals("draft-copy",request.getString("path"))
        val fields = JSONObject().put("body","Copy").put("to","second@example.invalid")
            .put("localDraft",JSONObject()).put("composeOwner",account).put("password","ignored")
            .put("attachments",JSONArray().put(JSONObject().put("name","file.txt")))
        val result = request.put("editor", fields)
        val copy = source.editor(result)
        assertEquals("Copy",copy.getString("body"))
        assertEquals("file.txt",copy.getJSONArray("attachments").getJSONObject(0).getString("name"))
        assertFalse(copy.has("localDraft") || copy.has("composeOwner") || copy.has("password"))
        for ((key, value) in mapOf("id" to 11, "folderKey" to "Inbox", "key" to "imap:12:17",
            "owner" to JSONObject().put("host","fixture.invalid").put("user","second"))) {
            assertTrue(runCatching { source.editor(JSONObject(result.toString()).put(key,value)) }.isFailure)
        }
    }

    @Test fun unifiedDraftsOnlyDeduplicateTheExactOwnerFolderAndUid() {
        val account = JSONObject().put("host","fixture.invalid").put("user","first")
        val folder = JSONObject().put("key","Drafts").put("unifiedFolder","drafts")
        val source = JSONObject().put("owner",account).put("index",2).put("folder",0)
            .put("folders",JSONArray().put(folder))
        val view = JSONObject().put("unified",true).put("accountCounts",JSONArray().put(source))
        val row = JSONObject().put("accountIndex",2).put("folder",0).put("key","imap:11:17")
        val draft = SavedDraft("fixture.invalid" to "first",
            JSONObject().put("providerKey","imap:11:17").put("providerFolder","Drafts"))
        assertTrue(draft.mirrors(view,row))
        account.put("user","second")
        assertFalse(draft.mirrors(view,row))
        account.put("user","first")
        row.put("key","imap:12:17")
        assertFalse(draft.mirrors(view,row))
        row.put("key","imap:11:17")
        folder.put("key","Sent")
        assertFalse(draft.mirrors(view,row))
    }

    @Test fun profilePreviewAndRefreshUseAccountPages() = mounted { owner ->
        val host = "mail.invalid"
        val user = "test@example.invalid"
        val account = JSONObject().put("host", host).put("user", user)
        owner.model.javaClass.getDeclaredField("records").apply { isAccessible = true }.set(owner.model, listOf(account))
        owner.model.settingsIndex = 0
        val prefs = MailAccountPreferences(owner, host, user)
        fun shown() = views(owner.window.decorView).filter { it.isShown }
        fun tap(title: String) {
            assertTrue(shown().filterIsInstance<NativeSettingsRow>().single { it.titleView.text.toString() == title }.performClick())
            layout(owner)
        }
        fun save() {
            val menu = owner.toolbar.menu
            assertTrue(menu.performIdentifierAction(menu.getItem(0).itemId, 0))
            layout(owner)
        }
        owner.serverSettings()
        layout(owner)
        tap("Profile picture")
        assertEquals("profile", owner.model.route)
        assertTrue(shown().filterIsInstance<TextView>().any { it.text.toString() == "TE" })
        val editors = shown().filterIsInstance<android.widget.EditText>().toList()
        editors.single { it.hint.toString().startsWith("Monogram") }.setText("AB")
        editors.single { it.hint.toString().startsWith("Account label") }.setText("Work")
        assertNull(prefs.label)
        assertTrue(shown().filterIsInstance<TextView>().any { it !is android.widget.EditText && it.text.toString() == "AB" })
        assertNull(prefs.monogram)
        save()
        assertEquals("AB", prefs.monogram)
        assertEquals("Work", owner.accountAlias("$user · $host"))
        tap("Profile picture")
        tap("Use default")
        save()
        assertNull(prefs.monogram)
        assertEquals("Work", prefs.label)
        tap("Auto-refresh")
        tap("12 hours")
        save()
        assertEquals(720, prefs.refreshMinutes)
        tap("Auto-refresh")
        val custom = shown().filterIsInstance<android.widget.EditText>().single()
        custom.setText("1441")
        save()
        assertEquals("auto-refresh", owner.model.route)
        assertEquals(720, prefs.refreshMinutes)
        custom.setText("47")
        save()
        assertEquals(47, prefs.refreshMinutes)
    }

    @Test fun actualSettingsNetNoOpRetainsAdapterReaderAndRowAnchor() = mounted { owner ->
        val (list,reader)=mailboxWithRetainedReader(owner)
        val adapter=list.adapter
        list.setSelectionFromTop(10,-8); layout(owner)
        val anchor=list.firstVisiblePosition; val top=list.getChildAt(0).top
        assertTrue(anchor>0)
        var notifications=0
        val observer=object:DataSetObserver(){override fun onChanged(){notifications++}}
        adapter.registerDataSetObserver(observer)
        try {
            owner.settings(); layout(owner)
            val settings = views(owner.window.decorView).filterIsInstance<ScrollView>()
                .single { it.isShown && it.accessibilityPaneTitle == "Settings" }
            val rows = views(settings).filterIsInstance<NativeSettingsRow>().filter { it.isShown }.toList()
            val titles = rows.map { it.titleView.text.toString() }
            assertFalse("Show message preview" in titles)
            assertEquals(listOf("Message text size", "Message preview", "Show senders as", "Swipe left", "Swipe right", "Connections", "Storage", "Backup", "Add account"), titles)
            assertTrue(rows.dropLast(1).all { it.parent === rows.first().parent })
            assertNotSame("Accounts have their own section", rows.first().parent, rows.last().parent)
            assertEquals(listOf("100%", "2 lines", "Names", "Move to Trash", "Select"), rows.take(5).map { it.valueView.text.toString() })
            owner.mailbox(); layout(owner)
            assertSame(adapter,list.adapter)
            assertSame("unrelated settings do not destroy renderer owner",reader,field<MessageReader?>(owner,"web"))
            assertEquals(anchor,list.firstVisiblePosition); assertEquals(top,list.getChildAt(0).top)
            assertEquals(0,notifications)
        } finally { adapter.unregisterDataSetObserver(observer) }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun formattingKeepsTheCursorAndRemovesOnlyItsOwnSpans() = mounted { owner ->
        val body = owner.field("Message", multiline = true).apply { bindMessageFormatting() }
        val sample = "**Heading**\n> **quoted**\n*em* ~~old~~ `code`"
        body.setText(sample)
        val text = body.text
        body.setSelection(5)
        val existing = Any()
        text.setSpan(existing, 2, 6, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        fun paint(at: Int) = android.text.TextPaint().apply {
            text.getSpans(at, at + 1, android.text.style.MetricAffectingSpan::class.java)
                .forEach { it.updateDrawState(this) }
        }
        assertTrue(paint(3).isFakeBoldText)
        assertFalse(paint(sample.indexOf("quoted")).isFakeBoldText)
        assertTrue(paint(sample.indexOf("em")).textSkewX < 0)
        assertTrue(paint(sample.indexOf("old")).isStrikeThruText)
        assertEquals(android.graphics.Typeface.MONOSPACE, paint(sample.indexOf("code")).typeface)
        assertEquals(sample, text.toString())
        text.delete(9, 11)
        assertFalse(paint(3).isFakeBoldText)
        assertEquals(5, body.selectionStart)
        assertEquals(2, text.getSpanStart(existing))
        assertTrue(paint(text.indexOf("old")).isStrikeThruText)
        val last = text.indexOf("*em*")
        text.insert(last, "> ")
        assertFalse(paint(text.indexOf("old")).isStrikeThruText)
        text.delete(last, last + 2)
        assertTrue(paint(text.indexOf("old")).isStrikeThruText)
        assertEquals(5, body.selectionStart)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun previewLinesDoNotCountSenderOrSubject() = mounted { owner ->
        val (list, _) = mailboxWithRetainedReader(owner)
        val long = "This should wrap over multiple lines in the actual inbox. ".repeat(4).trim()
        owner.model.page.value = page().apply { getJSONArray("rows").getJSONObject(0).put("preview", long) }
        layout(owner)
        fun checkLines(count: Int) {
            val row = list.getChildAt(0)
            val subject = row.findViewById<TextView>(smallthingz.ui.R.id.message_list_second_line)
            assertEquals("Subject 0", subject.text.toString())
            val preview = row.findViewById<TextView>(smallthingz.ui.R.id.message_list_preview)
            assertEquals(long, preview.text.toString())
            assertEquals(count, preview.maxLines)
            assertEquals(count, preview.lineCount)
            assertTrue(preview.layout.getLineBottom(count - 1) <= preview.height)
        }
        checkLines(2)
        owner.settings(); layout(owner)
        owner.mailSettings.set("lines", 3)
        owner.mailbox(); layout(owner)
        checkLines(3)
    }

    @Test fun actualSwipeChangeRebindsRecipeWithoutLosingSelectionOrScroll() = mounted { owner ->
        val (list,reader)=mailboxWithRetainedReader(owner)
        val adapter=list.adapter
        list.setSelectionFromTop(10,-8); layout(owner)
        val selected=list.getChildAt(0) as NativeMessageItemView
        assertTrue(selected.performLongClick()); layout(owner)
        val selection=field<MutableSet<Int>>(field<Any>(owner,"rows"),"selection")
        assertEquals(1,selection.size); val selectedId=selection.single()
        val anchor=list.firstVisiblePosition; val top=list.getChildAt(0).top
        assertTrue(anchor>0)
        val before=list.getChildAt(0) as NativeMessageItemView
        assertTrue(field<Boolean>(before,"previewLinesEnabled"))
        owner.settings(); layout(owner)
        owner.mailSettings.set("right", 3)
        owner.mailbox(); layout(owner)
        assertSame(adapter,list.adapter)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        assertEquals(setOf(selectedId),selection)
        assertEquals(anchor,list.firstVisiblePosition); assertEquals(top,list.getChildAt(0).top)
        val after=list.getChildAt(0) as NativeMessageItemView
        assertTrue(field<Boolean>(after,"previewLinesEnabled")); assertNotSame(before,after)
        // A gesture-only change must invalidate the old row callback recipe,
        // while retaining the visible reader and the same list owner.
        val previous=snapshot(owner)
        owner.mailSettings.set("left",2)
        applyActualPresentation(owner,previous,snapshot(owner)); layout(owner)
        val gestureRow=list.getChildAt(0) as NativeMessageItemView
        assertNotSame(after,gestureRow)
        assertSame(reader,field<MessageReader?>(owner,"web")); assertSame(adapter,list.adapter)
        assertEquals(anchor,list.firstVisiblePosition);assertEquals(top,list.getChildAt(0).top)
        assertEquals(setOf(selectedId),selection)
        // Resizing the same mounted viewport keeps the owner/anchor and the
        // newly bound native swipe callback acts on the actual selected row.
        layout(owner,320,520)
        assertSame(adapter,list.adapter);assertSame(reader,field<MessageReader?>(owner,"web"))
        assertEquals(anchor,list.firstVisiblePosition)
        // The native ListView independently normalizes -8 to 0 on this
        // actual viewport resize (also verified without settings changes).
        assertEquals(0,list.getChildAt(0).top)
        val active=list.getChildAt(0) as NativeMessageItemView
        assertTrue(active.width>160)
        val x=active.width/2f;val y=active.height/2f;val start=SystemClock.uptimeMillis()
        fun touch(action:Int,position:Float,delay:Long){
            val event=MotionEvent.obtain(start,start+delay,action,position,y,0)
            try{event.source=InputDevice.SOURCE_TOUCHSCREEN;active.dispatchTouchEvent(event)}finally{event.recycle()}
        }
        touch(MotionEvent.ACTION_DOWN,x,0);touch(MotionEvent.ACTION_MOVE,x-75f,30)
        assertTrue("real native swipe started",active.translationX<0f)
        touch(MotionEvent.ACTION_UP,x-75f,60);layout(owner,320,520)
        assertTrue("new left-swipe selection callback",selection.isEmpty())
    }

    @Test fun actualFontOwnerUpdateKeepsNativeTextAndHtmlDocument() = mounted { owner ->
        val (list,reader)=mailboxWithRetainedReader(owner)
        val adapter=list.adapter
        val plainPage=page(reading=true)
        owner.model.reading=true; owner.model.page.value=plainPage; layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        val text=field<TextView>(reader,"text"); val plain=field<ScrollView>(reader,"plain")
        assertTrue(text.text.toString().contains("Synthetic body 1")); plain.scrollTo(0,90)
        val beforeText=text.text; val initialSize=text.textSize
        val previous=snapshot(owner)
        owner.mailSettings.set("font",125)
        applyActualPresentation(owner,previous,snapshot(owner)); layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web")); assertSame(adapter,list.adapter)
        assertSame(text,field<TextView>(reader,"text")); assertSame(beforeText,text.text)
        assertEquals(initialSize*1.25f,text.textSize,.1f); assertTrue(plain.scrollY>0)
        val rich=page(reading=true,rich=true)
        owner.model.page.value=rich; layout(owner)
        val deadline=System.nanoTime()+3_000_000_000L
        var web:WebView?=null
        while(System.nanoTime()<deadline){
            settle(); layout(owner)
            web=views(reader).filterIsInstance<WebView>().firstOrNull()
            if(web!=null && field<Any?>(reader,"document")!=null)break
            Thread.sleep(15)
        }
        val browser=requireNotNull(web)
        assertEquals(125,browser.settings.textZoom)
        val payload=requireNotNull(field<Any?>(reader,"payload")); val document=requireNotNull(field<Any?>(reader,"document"))
        val epoch=field<Long>(reader,"viewEpoch"); val oldUrl=shadowOf(browser).lastLoadedUrl
        val committed=field<Any?>(reader,"committedDocument");val client=browser.webViewClient
        assertNotNull(oldUrl);assertTrue(browser.settings.blockNetworkLoads)
        assertFalse(browser.settings.javaScriptEnabled);assertFalse(browser.settings.allowFileAccess);assertFalse(browser.settings.allowContentAccess)
        val beforeRich=snapshot(owner)
        owner.mailSettings.set("font",140)
        applyActualPresentation(owner,beforeRich,snapshot(owner)); layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        assertSame(browser,views(reader).filterIsInstance<WebView>().single())
        assertEquals(140,browser.settings.textZoom)
        assertSame(payload,field<Any?>(reader,"payload")); assertSame(document,field<Any?>(reader,"document"))
        assertEquals(epoch,field<Long>(reader,"viewEpoch")); assertEquals(oldUrl,shadowOf(browser).lastLoadedUrl)
        assertSame(committed,field<Any?>(reader,"committedDocument"));assertSame(client,browser.webViewClient)
        assertTrue(browser.settings.blockNetworkLoads);assertFalse(browser.settings.javaScriptEnabled)
        assertFalse(browser.settings.allowFileAccess);assertFalse(browser.settings.allowContentAccess)
        val unchanged=snapshot(owner);applyActualPresentation(owner,unchanged,unchanged);layout(owner)
        assertSame(document,field<Any?>(reader,"document"));assertEquals(oldUrl,shadowOf(browser).lastLoadedUrl)
    }

    // For the direct font/gesture branch exercise the actual old/new owner
    // methods called by Settings cleanup, not a fake renderer or callback.
    private fun snapshot(owner:MainActivity):Any? = owner.mailSettings.javaClass.methods
        .singleOrNull{it.name=="presentation" && it.parameterCount==0}?.invoke(owner.mailSettings)
    private fun applyActualPresentation(owner:MainActivity,previous:Any?,next:Any?) {
        val method=owner.javaClass.declaredMethods.singleOrNull{it.name.startsWith("applyPresentationSettings") && it.parameterCount==2}
        if(method!=null)method.apply{isAccessible=true}.invoke(owner,previous,next)
        else owner.javaClass.declaredMethods.single{it.name.startsWith("resetAppearance") && it.parameterCount==0}.apply{isAccessible=true}.invoke(owner)
    }
    private fun mailboxWithRetainedReader(owner:MainActivity):Pair<ListView,MessageReader> {
        owner.model.reading=true; owner.model.page.value=page(reading=true); layout(owner)
        val reader=requireNotNull(field<MessageReader?>(owner,"web"))
        assertTrue(field<TextView>(reader,"text").text.toString().contains("Synthetic body 1"))
        owner.model.reading=false; owner.model.page.value=page(); layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        val list=views(owner.window.decorView).filterIsInstance<ListView>().single{it.isShown}
        assertTrue(list.isAttachedToWindow && list.childCount>0 && list.adapter.count==40)
        return list to reader
    }
    private fun page(reading:Boolean=false,rich:Boolean=false):JSONObject {
        val rows=JSONArray()
        repeat(40){i-> rows.put(JSONObject().put("id",i).put("key","fixture:$i").put("subject","Subject $i")
            .put("sender","Synthetic sender").put("address","fixture@example.invalid").put("preview","Synthetic preview $i").put("read",true)) }
        return JSONObject().put("folder",0).put("folders",JSONArray().put(JSONObject().put("id",0).put("key","INBOX").put("name","Inbox")))
            .put("rows",rows).apply{if(reading){put("selected",0);put("body","Header\n\n"+(1..120).joinToString("\n"){"Synthetic body $it"})
                if(rich)put("rich","<p>Header</p><p>Safe reconstructed <a href=\"https://example.invalid\">link</a></p>")}}
    }
    private fun assertMountedApplication(owner:MainActivity,app:Application) {
        assertSame("Activity vs fixture Application",app,owner.application)
        assertSame("model vs Activity Application",owner.application,owner.model.getApplication<Application>())
    }
    private fun publicButtonFacts(button:smallthingz.ui.components.NativeMaterialButtonView):String {
        val rect=android.graphics.Rect();val global=button.getGlobalVisibleRect(rect)
        val location=IntArray(2);button.getLocationOnScreen(location)
        val ancestors=generateSequence(button as View?){it.parent as? View}.joinToString("/"){
            "${it.javaClass.simpleName}:alpha=${it.alpha}:importance=${it.importantForAccessibility}:shown=${it.isShown}"
        }
        val node=button.createAccessibilityNodeInfo()
        return "${button.label.getText()}/${button.width}x${button.height}/attached=${button.isAttachedToWindow}/shown=${button.isShown}/window=${button.windowVisibility}/focus=${button.hasWindowFocus()}/global=$global:$rect/screen=${location.toList()}/ancestors=$ancestors/label=${node?.contentDescription}/role=${node?.className}/visible=${node?.isVisibleToUser}"
    }
    private fun mounted(accessibility:Boolean=false,test:(MainActivity)->Unit) {
        val app=RuntimeEnvironment.getApplication()
        app.getSharedPreferences("appearance",0).edit().clear().commit()
        val manager=checkNotNull(app.getSystemService(android.view.accessibility.AccessibilityManager::class.java))
        val shadow=shadowOf(manager);val oldEnabled=manager.isEnabled;val oldExplore=manager.isTouchExplorationEnabled
        if(accessibility){shadow.setEnabled(true);shadow.setTouchExplorationEnabled(true)}
        val set=ValueAnimator::class.java.getDeclaredMethod("setDurationScale",Float::class.javaPrimitiveType).apply{isAccessible=true}
        val get=ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply{isAccessible=true}
        val old=get.invoke(null) as Float;set.invoke(null,0f)
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner=controller.get();assertFalse(MailEngine.available);assertTrue(owner.model.accounts.value.isEmpty())
            if(accessibility){
                controller.windowFocusChanged(true);layout(owner)
                val decor=owner.window.decorView
                assertTrue(manager.isEnabled && manager.isTouchExplorationEnabled)
                assertTrue(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus() && decor.visibility==View.VISIBLE)
                val before=decor.windowVisibility
                val rect=android.graphics.Rect();val visible=decor.getGlobalVisibleRect(rect)
                println("synthetic mounted window before compositor: visibility=$before global=$visible:$rect size=${decor.width}x${decor.height}")
                // Existing focused MyMail host fixture documents that Robolectric
                // may leave AttachInfo GONE after normal visible/focus lifecycle
                // because there is no compositor. Emulate only that missing
                // framework visibility callback for an actually attached,
                // focused and shown decor; do not touch the button or delegate.
                if(before==View.GONE){
                    val info=org.robolectric.util.ReflectionHelpers.getField<Any>(decor,"mAttachInfo")
                    org.robolectric.util.ReflectionHelpers.setField(info,"mWindowVisibility",View.VISIBLE)
                }
                assertEquals("active mounted framework window",View.VISIBLE,decor.windowVisibility)
                assertTrue("actual root must have visible global bounds",decor.getGlobalVisibleRect(rect)&&!rect.isEmpty)
            }
            layout(owner);test(owner)
        } finally {
            controller.pause().stop().destroy();set.invoke(null,old)
            if(accessibility){shadow.setTouchExplorationEnabled(oldExplore);shadow.setEnabled(oldEnabled)}
        }
    }
    private fun layout(owner:MainActivity,width:Int=360,height:Int=640) {
        val root=owner.window.decorView;settle()
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
        root.layout(0,0,width,height);settle()
    }
    private fun settle()=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(35))
    private fun views(view:View):Sequence<View> = sequence{yield(view);if(view is ViewGroup)for(i in 0 until view.childCount)yieldAll(views(view.getChildAt(i)))}
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner:Any,name:String):T=owner.javaClass.getDeclaredField(name).apply{isAccessible=true}.get(owner) as T
}
