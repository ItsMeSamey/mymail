-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault
-keep class app.smallthings.email.visual.ReleaseReaderRunner {
    public <init>();
    public void onCreate(android.os.Bundle);
}
-keep class app.smallthings.email.visual.PerformanceRoutesTest {
    public <init>();
    public void measureRealRoutes();
}
-keep class app.smallthings.email.visual.ReleaseReaderAccountGuardTest {
    public <init>();
    public void secondSeedRejectsOccupiedPrivateFixture();
}
