# These are the only target entry points called by the companion benchmark APK.
-keep class app.smallthings.email.readerbenchmark.ReleaseReaderBridge {
    public static void measure(android.app.Instrumentation,android.os.Bundle);
    public static void verifyAccountGuard(android.app.Instrumentation,android.os.Bundle);
}
