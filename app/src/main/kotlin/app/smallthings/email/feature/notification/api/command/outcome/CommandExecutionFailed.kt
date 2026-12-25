package app.smallthings.email.feature.notification.api.command.outcome

import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.content.Notification

/**
 * Represents a failure that occurred while attempting to execute a command.
 *
 * Use this when a command was recognized and supported, but its execution failed due to an error
 * (e.g., I/O failure, unexpected state, or an exception thrown by the underlying system).
 *
 * @param TNotification The type of notification associated with the command.
 * @property command The command whose execution failed. May be null if the command couldn't be
 *                   fully constructed.
 * @property message A human-readable description of the failure. Defaults to a generic message.
 * @property throwable An optional exception that provides additional context about the failure.
 */
data class CommandExecutionFailed<out TNotification : Notification>(
    override val command: NotificationCommand<out TNotification>,
    val message: String = "Command failed to execute.",
    val throwable: Throwable? = null,
) : Failure<TNotification>

data class CommandNotCreated<out TNotification : Notification>(
    val message: String,
) : Failure<TNotification> {
    override val command: NotificationCommand<out TNotification>? = null
}

/**
 * Represents a command that cannot be executed because it is not supported in the current context.
 *
 * Typical reasons include disabled feature flags or an unknown/unsupported command on the
 * current platform or build variant.
 *
 * @param TNotification The type of notification associated with the command.
 * @property command The command that was deemed unsupported. May be null when the unsupported
 *                   state is determined before a concrete command instance is created.
 * @property reason The specific reason why the command is not supported.
 */
data class UnsupportedCommand<out TNotification : Notification>(
    override val command: NotificationCommand<out TNotification>?,
    val reason: Reason,
) : Failure<TNotification> {

    /**
     * Describes why a command is unsupported.
     */
    sealed interface Reason {
        /**
         * The command is behind a feature flag that is currently disabled.
         *
         * @property key The feature flag key that disabled this command.
         */
        data class FeatureFlagDisabled(val key: FeatureFlagKey) : Reason

        /**
         * A generic, unknown reason for an unsupported command.
         *
         * @property message A human-readable description of the issue.
         * @property throwable An optional underlying exception that provides more context.
         */
        data class Unknown(val message: String, val throwable: Throwable? = null) : Reason
    }
}
