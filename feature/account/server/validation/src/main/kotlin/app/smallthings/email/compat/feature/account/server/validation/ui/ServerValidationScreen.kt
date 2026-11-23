package app.smallthings.email.compat.feature.account.server.validation.ui

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.common.provider.BrandNameProvider

fun ServerValidationScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: () -> Unit,
    onBack: () -> Unit,
    viewModel: ServerValidationContract.ViewModel,
    brandNameProvider: BrandNameProvider,
    title: String? = null,
): View = NativeServerValidationView(context, lifecycleOwner, viewModel,
    title ?: brandNameProvider.brandName, onNext, onBack)
