package app.smallthings.email.legacy.job

import app.smallthings.email.backend.LaunchBackend
import org.junit.Test

class PeriodicMailPolicyTest {
    @Test fun eachDenialStopsEarlierThanEveryFollowingObservation() {
        for (deny in 0..6) {
            var state = 0
            val observed = mutableListOf<Int>()
            while (state in 0..5) {
                observed.add(state)
                state = LaunchBackend.periodicAdvance(state, state != deny)
            }
            check(observed == (0..minOf(deny, 5)).toList())
            if (deny == 6) {
                check(state == 6)
            } else {
                check(state.inv() == deny)
                check(LaunchBackend.periodicSkipMessage(state).isNotEmpty())
            }
        }
        check(LaunchBackend.periodicSkipMessage(-1) == "Retiring periodic mail sync for a missing account.")
        check(LaunchBackend.periodicSkipMessage(-6) == "Account requires sign-in. Skipping mail sync.")
    }

    @Test fun mailboxFailureOverridesIncompletenessButAmbiguityNeverRetries() {
        val finish = LaunchBackend.SyncRule.PeriodicResult
        check(finish.plan(a = false, b = false) == 2)
        check(finish.plan(a = false, b = true) == 0)
        check(finish.plan(a = true, b = false) == 1)
        check(finish.plan(a = true, b = true) == 1)
    }
}
