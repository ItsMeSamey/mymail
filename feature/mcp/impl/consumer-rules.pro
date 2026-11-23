# WorkManager persists this class name and constructs it using the standard public constructor.
-keep,allowoptimization class app.smallthings.email.feature.mcp.runtime.McpOperationWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
