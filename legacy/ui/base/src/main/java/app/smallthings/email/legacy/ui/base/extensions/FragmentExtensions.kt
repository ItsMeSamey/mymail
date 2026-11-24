package app.smallthings.email.legacy.ui.base.extensions

import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentTransaction
import app.smallthings.email.legacy.ui.base.R

inline fun FragmentActivity.fragmentTransaction(crossinline block: FragmentTransaction.() -> Unit) {
    with(supportFragmentManager.beginTransaction()) {
        block()
        commit()
    }
}

inline fun FragmentActivity.fragmentTransactionWithBackStack(
    name: String? = null,
    crossinline block: FragmentTransaction.() -> Unit,
) {
    fragmentTransaction {
        withRouteMotion()
        block()
        addToBackStack(name)
    }
}

/** Only the arriving fragment animates; leaving forms and their controls retire immediately. */
fun FragmentTransaction.withRouteMotion(): FragmentTransaction =
    setCustomAnimations(R.animator.email_route_forward, 0, R.animator.email_route_back, 0)

fun <T : Fragment> T.withArguments(block: Bundle.() -> Unit) = apply {
    arguments = Bundle().apply(block)
}
