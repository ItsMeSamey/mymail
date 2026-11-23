package app.smallthings.email.compat.feature.account.server.validation.ui.fake

import app.smallthings.email.core.common.provider.BrandNameProvider

internal object FakeBrandNameProvider : BrandNameProvider {
    override val brandName: String = "Fake Brand Name"
}
