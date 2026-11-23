package app.smallthings.email.compat.feature.migration.qrcode.payload

import app.smallthings.email.legacy.account.DeletePolicyProvider
import app.smallthings.email.core.android.account.DeletePolicy

class FakeDeletePolicyProvider : DeletePolicyProvider {
    override fun getDeletePolicy(accountType: String): DeletePolicy {
        return DELETE_POLICY
    }

    companion object {
        val DELETE_POLICY = DeletePolicy.ON_DELETE
    }
}
