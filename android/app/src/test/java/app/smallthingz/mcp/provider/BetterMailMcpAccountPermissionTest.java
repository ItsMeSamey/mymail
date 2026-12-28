package app.smallthingz.mcp.provider;

import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Binder;
import app.smallthingz.bettermail.mcp.McpAccountDirectory;
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Actual BetterMail provider + SDK Binder, with only synthetic owner metadata.
 * No native mailbox client is reached: cached reads of unapproved accounts
 * must fail before that code, and the selected tool lists metadata only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class BetterMailMcpAccountPermissionTest {
    private static final Class<app.smallthingz.bettermail.mcp.McpProviderService> MAIL =
            app.smallthingz.bettermail.mcp.McpProviderService.class;

    private static JSONObject fakeAccount(String user) throws Exception {
        return new JSONObject().put("host", "mail.example.invalid").put("user", user);
    }

    private static String scope(Context app, String user) {
        return McpAccountDirectory.INSTANCE.resources(app).stream()
                .filter(account -> user.equals(account.getEmail())).findFirst().orElseThrow().getId();
    }

    private static McpCaller installCaller(Context app) {
        String name = "example.permission.client";
        int uid = 17231;
        PackageInfo pkg = new PackageInfo();
        pkg.packageName = name;
        pkg.applicationInfo = new ApplicationInfo();
        pkg.applicationInfo.packageName = name;
        pkg.applicationInfo.uid = uid;
        pkg.applicationInfo.enabled = true;
        pkg.applicationInfo.nonLocalizedLabel = name;
        pkg.firstInstallTime = 120000L;
        pkg.signingInfo = new SigningInfo();
        shadowOf(pkg.signingInfo).setSignatures(new Signature[]{new Signature(new byte[]{1, 7, 4})});
        ShadowPackageManager pm = shadowOf(app.getPackageManager());
        pm.installPackage(pkg);
        pm.setPackagesForUid(uid, name);
        return McpCaller.resolve(app, uid);
    }

    private static final class Reply extends IAndroidMcpCallback.Stub {
        private final CountDownLatch delivered = new CountDownLatch(1);
        int status = -1;
        String message;
        @Override public void complete(int status, String message, PendingIntent ignored) {
            this.status = status;
            this.message = message;
            delivered.countDown();
        }
        void await() throws Exception {
            assertTrue("Provider callback was not delivered", delivered.await(5, TimeUnit.SECONDS));
        }
    }

    private static JSONObject params() throws Exception {
        return new JSONObject().put("_meta", new JSONObject()
                .put("io.modelcontextprotocol/protocolVersion", Rpc.VERSION)
                .put("io.modelcontextprotocol/clientCapabilities", new JSONObject()));
    }

    private static Reply rpc(IAndroidMcpProvider binder, String method, JSONObject params) throws Exception {
        Reply reply = new Reply();
        binder.rpc(new JSONObject().put("id", "synthetic-1").put("jsonrpc", "2.0")
                .put("method", method).put("params", params).toString(), reply);
        reply.await();
        return reply;
    }

    private static Reply tool(IAndroidMcpProvider binder, String name, JSONObject args) throws Exception {
        return rpc(binder, "tools/call", params().put("name", name).put("arguments", args));
    }

    private static Set<String> visibleAccounts(IAndroidMcpProvider binder) throws Exception {
        Reply reply = tool(binder, "accounts.list", new JSONObject());
        assertEquals(0, reply.status);
        JSONArray accounts = new JSONObject(reply.message).getJSONObject("result")
                .getJSONObject("structuredContent").getJSONArray("accounts");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < accounts.length(); i++) ids.add(accounts.getJSONObject(i).getString("account_id"));
        return ids;
    }

    private static void approve(Context app, Grants grants, McpProviderService provider,
                                String service, McpCaller caller, String... ids) throws Exception {
        Collection<McpTool> tools = provider.registeredTools();
        Collection<McpResourceScope> resources = provider.registeredResources();
        Grants.Pending offer = grants.issue(service, McpConsentActivity.class.getName(), caller, tools, resources);
        List<String> selected = new java.util.ArrayList<>(List.of("accounts.list", "folders.list"));
        for (String id : ids) selected.add(McpResourceScope.key(id));
        grants.approve(offer, selected, app);
    }

    @Test public void independentAccountsAndToolsStayScopedThroughRemovalAndReenrollment() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        JSONObject a = fakeAccount("first@example.invalid");
        JSONObject b = fakeAccount("second@example.invalid");
        JSONObject c = fakeAccount("future@example.invalid");
        McpAccountDirectory.INSTANCE.committed(app, List.of(a, b), null);
        String first = scope(app, "first@example.invalid"), second = scope(app, "second@example.invalid");
        assertNotEquals(first, second);
        McpCaller caller = installCaller(app);
        Grants grants = Grants.get(app);
        ServiceController<app.smallthingz.bettermail.mcp.McpProviderService> serviceOwner =
                Robolectric.buildService(MAIL).create();
        McpProviderService provider = serviceOwner.get();
        ComponentName component = new ComponentName(app, MAIL);
        String service = component.flattenToString();
        ServiceInfo manifest = app.getPackageManager().getServiceInfo(component, 0);
        assertTrue(manifest.exported);
        assertNotEquals("Provider discovery requires a description resource", 0, manifest.descriptionRes);
        CharSequence description = app.getPackageManager().getText(manifest.packageName,
                manifest.descriptionRes, manifest.applicationInfo);
        assertNotNull("Published description resource must resolve", description);
        assertTrue(description.toString().contains("selected"));
        ActivityInfo consent = app.getPackageManager().getActivityInfo(
                new ComponentName(app, McpConsentActivity.class), 0);
        assertFalse("Standard SDK consent must remain private", consent.exported);
        assertTrue(provider.requiresResourceSelection());
        IAndroidMcpProvider binder = IAndroidMcpProvider.Stub.asInterface(
                provider.onBind(new Intent(McpProviderService.ACTION)));
        int previousUid = Binder.getCallingUid();
        try {
            approve(app, grants, provider, service, caller, first);
            ShadowBinder.setCallingUid(caller.uid);
            assertEquals(Set.of(first), visibleAccounts(binder));
            Reply listed = rpc(binder, "tools/list", params());
            assertEquals(0, listed.status);
            JSONArray rows = new JSONObject(listed.message).getJSONObject("result").getJSONArray("tools");
            Set<String> names = new HashSet<>();
            for (int i = 0; i < rows.length(); i++) names.add(rows.getJSONObject(i).getString("name"));
            assertEquals(Set.of("accounts.list", "folders.list"), names);
            Reply other = tool(binder, "folders.list", new JSONObject().put("account_id", second));
            assertEquals("Denied before native mailbox access", 2, other.status);
            Reply unselectedTool = tool(binder, "settings.get", new JSONObject());
            assertEquals(0, unselectedTool.status);
            assertTrue(new JSONObject(unselectedTool.message).has("error"));

            McpAccountDirectory.INSTANCE.committed(app, List.of(a, b, c), null);
            String third = scope(app, "future@example.invalid");
            assertEquals(Set.of(first), visibleAccounts(binder));
            assertEquals(2, tool(binder, "folders.list", new JSONObject().put("account_id", third)).status);

            // The user changes their explicit selection to include A and B, not C.
            ShadowBinder.setCallingUid(previousUid);
            approve(app, grants, provider, service, caller, first, second);
            ShadowBinder.setCallingUid(caller.uid);
            assertEquals(Set.of(first, second), visibleAccounts(binder));
            McpAccountDirectory.INSTANCE.retire(app, a);
            assertEquals(Set.of(second), visibleAccounts(binder));
            assertEquals(2, tool(binder, "folders.list", new JSONObject().put("account_id", first)).status);
            McpAccountDirectory.INSTANCE.committed(app, List.of(b, c), null);
            McpAccountDirectory.INSTANCE.committed(app, List.of(a, b, c), a);
            String replacement = scope(app, "first@example.invalid");
            assertNotEquals("Re-enrollment never inherits the removed account grant", first, replacement);
            assertEquals(Set.of(second), visibleAccounts(binder));
            assertEquals(2, tool(binder, "folders.list", new JSONObject().put("account_id", replacement)).status);
            assertEquals(2, tool(binder, "folders.list", new JSONObject().put("account_id", third)).status);

            McpApproval approval = McpProviderService.approvedClients(app, MAIL).get(0);
            assertEquals(Set.of(first, second), new HashSet<>(approval.resourceNames));
            McpProviderService.revokeClient(app, MAIL, approval.installationKey);
            assertEquals(1, tool(binder, "accounts.list", new JSONObject()).status);
        } finally {
            ShadowBinder.setCallingUid(previousUid);
            serviceOwner.destroy();
            grants.close();
            ReflectionHelpers.setStaticField(Grants.class, "instance", null);
            Map<?, ?> catalogs = ReflectionHelpers.getStaticField(McpProviderService.class, "CATALOGS");
            catalogs.clear();
            Map<?, ?> live = ReflectionHelpers.getStaticField(McpProviderService.class, "LIVE_SERVICES");
            live.clear();
        }
    }
}
