package app.smallthings.email.mcp.broker;

import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;
import app.smallthings.email.mcp.fixture.ITestBroker;
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/** No discovery action, network permission, arbitrary component or user-provided target. */
public final class TestBrokerService extends Service {
    private static final String HOST = "app.smallthings.email.mcp.tests";
    private static final String PROVIDER = "app.smallthings.email.feature.mcp.android.McpProviderService";
    private static final String ACTION = "app.smallthingz.mcp.android.BIND_PROVIDER_V1";
    private final Semaphore slot = new Semaphore(1);

    @Override public void onCreate() {
        super.onCreate();
        if ((!getPackageName().equals("app.smallthings.email.mcp.broker") &&
             !getPackageName().equals("app.smallthings.email.mcp.broker.other")) ||
            (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0 ||
            (getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) == 0) {
            throw new SecurityException("Fixture package required");
        }
    }

    private void verifyCaller() throws PackageManager.NameNotFoundException {
        int uid = Binder.getCallingUid();
        String[] packages = getPackageManager().getPackagesForUid(uid);
        ApplicationInfo host = getPackageManager().getApplicationInfo(HOST, 0);
        if (packages == null || packages.length != 1 || !HOST.equals(packages[0]) ||
            host.uid != uid || uid == Process.myUid() ||
            (host.flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0 ||
            (host.flags & ApplicationInfo.FLAG_TEST_ONLY) == 0 ||
            getPackageManager().checkSignatures(uid, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Fixture caller required");
        }
    }

    private final ITestBroker.Stub bridge = new ITestBroker.Stub() {
        @Override public String invoke(int operation, String message) {
            try {
                verifyCaller();
                if (operation < 0 || operation > 2 ||
                    (operation == 2 && (message == null ||
                        message.getBytes(StandardCharsets.UTF_8).length > 16 * 1024))) {
                    return failure("invalid_fixture_request");
                }
                if (!slot.tryAcquire()) return failure("fixture_busy");
                try { return invokeProvider(operation, message); }
                finally { slot.release(); }
            } catch (Exception ignored) {
                return failure("fixture_denied");
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return bridge; }

    private String invokeProvider(int operation, String message) throws Exception {
        CountDownLatch connected = new CountDownLatch(1);
        AtomicReference<IAndroidMcpProvider> provider = new AtomicReference<>();
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                if (name.getPackageName().equals(HOST) && name.getClassName().equals(PROVIDER)) {
                    provider.set(IAndroidMcpProvider.Stub.asInterface(service));
                }
                connected.countDown();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                provider.set(null);
            }
        };
        boolean bound = bindService(new Intent(ACTION).setComponent(new ComponentName(HOST, PROVIDER)),
            connection, BIND_AUTO_CREATE);
        if (!bound) return failure("fixture_bind_failed");
        try {
            if (!connected.await(2, TimeUnit.SECONDS) || provider.get() == null) return failure("fixture_bind_timeout");
            CountDownLatch complete = new CountDownLatch(1);
            AtomicReference<String> result = new AtomicReference<>();
            IAndroidMcpCallback callback = new IAndroidMcpCallback.Stub() {
                @Override public void complete(int status, String response, PendingIntent consent) {
                    try {
                        JSONObject value = new JSONObject();
                        value.put("status", status);
                        value.put("broker_uid", Process.myUid());
                        value.put("message", response == null ? JSONObject.NULL : response);
                        value.put("has_consent", consent != null);
                        if (consent != null) {
                            value.put("creator_package", consent.getCreatorPackage());
                            value.put("creator_uid", consent.getCreatorUid());
                            if (Build.VERSION.SDK_INT >= 31) {
                                value.put("immutable", consent.isImmutable());
                                value.put("activity", consent.isActivity());
                            }
                        }
                        result.compareAndSet(null, value.toString());
                    } catch (Exception ignored) {
                        result.compareAndSet(null, failure("fixture_callback_invalid"));
                    } finally { complete.countDown(); }
                }
            };
            if (operation == 0) provider.get().getAccess(callback);
            else if (operation == 1) provider.get().requestConsent(callback);
            else provider.get().rpc(message, callback);
            if (!complete.await(6, TimeUnit.SECONDS)) return failure("fixture_rpc_timeout");
            return result.get();
        } finally {
            unbindService(connection);
        }
    }

    private static String failure(String code) {
        return "{\"fixture_error\":\"" + code + "\"}";
    }
}
