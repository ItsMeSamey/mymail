# The separate ordinary timing APK supplies this callback. Its five-Object invocation
# descriptor must match the target's interface dispatch after both R8 passes.
-keep interface kotlin.jvm.functions.Function5 {
    public abstract java.lang.Object invoke(java.lang.Object,java.lang.Object,java.lang.Object,java.lang.Object,java.lang.Object);
}

# The nondebuggable QA runner enters the target's actual feature-flag graph here.
-keep class app.smallthings.email.visual.DeliveryReaderFlags {
    public static void verify(android.app.Instrumentation);
}
