# App-owned benchmark entry points called by the companion APK.
-keep class app.smallthings.email.readerbenchmark.ReleaseReaderBridge {
    public static void measure(android.app.Instrumentation,android.os.Bundle);
    public static void verifyAccountGuard(android.app.Instrumentation,android.os.Bundle);
}

# AndroidJUnitRunner uses these before JUnit starts and again when it sends instrumentation status.
-keep class androidx.tracing.Trace {
    public static void beginSection(java.lang.String);
    public static void endSection();
    public static void forceEnableAppTracing();
}

# AndroidX TestDirCalculator creates Kotlin lambdas in the separately optimized companion.
-keep class kotlin.jvm.internal.Lambda {
    public <init>(int);
}

# AndroidX TestDirCalculator constructs and accesses both delegates in the runner APK.
-keep class kotlin.LazyKt
-keep class kotlin.LazyKt__LazyKt
-keep class kotlin.LazyKt__LazyJVMKt {
    public static kotlin.Lazy lazy(kotlin.jvm.functions.Function0);
}
-keep interface kotlin.Lazy {
    public java.lang.Object getValue();
}
-keep interface kotlin.jvm.functions.Function0 {
    public java.lang.Object invoke();
}
