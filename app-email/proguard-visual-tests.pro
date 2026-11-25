# The instrumentation runner resolves test selectors by their original class/method names.
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault
-keep class androidx.test.runner.AndroidJUnitRunner { public <init>(); }
-keepclasseswithmembers,allowoptimization class app.smallthings.email.visual.** {
    @org.junit.Test <methods>;
    public <init>();
}
-keepclassmembers,allowoptimization class app.smallthings.email.visual.** {
    @org.junit.Before <methods>;
    @org.junit.After <methods>;
    @org.junit.Rule <fields>;
    @org.junit.Rule <methods>;
}
