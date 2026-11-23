package net.openid.appauth.internal;

/**
 * Disables the independent AppAuth logger before app initialization.
 *
 * AppAuth 0.11.1 exposes setInstance(), but its Logger constructor is package-private.
 * Keep this small adapter in that package; do not change OAuth request or callback handling.
 */
public final class PrivacyLogControl {
    private PrivacyLogControl() {
    }

    public static void install() {
        Logger.setInstance(new Logger(new Logger.LogWrapper() {
            @Override
            public void println(int priority, String tag, String message) {
                // Never forward authentication data to a logging sink.
            }

            @Override
            public boolean isLoggable(String tag, int level) {
                return false;
            }

            @Override
            public String getStackTraceString(Throwable throwable) {
                return "";
            }
        }));
    }
}
