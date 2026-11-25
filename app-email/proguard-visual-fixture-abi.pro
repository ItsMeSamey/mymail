# ComposerLocalHandoffBehaviorTest verifies the failed-source admission before sending.
# The instrumentation reads this field reflectively by its original name.
-keepclassmembers class app.smallthings.email.legacy.activity.MessageCompose {
    private boolean sourceFailed;
}
