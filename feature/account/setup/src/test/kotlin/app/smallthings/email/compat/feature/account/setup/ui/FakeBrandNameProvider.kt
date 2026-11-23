package app.smallthings.email.compat.feature.account.setup.ui

import app.smallthings.email.core.common.provider.BrandNameProvider

internal object FakeBrandNameProvider : BrandNameProvider {
    override val brandName: String = "Fake Brand Name"
}
