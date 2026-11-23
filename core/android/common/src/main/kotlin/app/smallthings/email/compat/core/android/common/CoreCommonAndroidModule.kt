package app.smallthings.email.compat.core.android.common

import app.smallthings.email.compat.core.android.common.camera.cameraModule
import app.smallthings.email.compat.core.android.common.contact.contactModule
import app.smallthings.email.core.android.common.resources.resourcesAndroidModule
import app.smallthings.email.core.common.coreCommonModule
import org.koin.core.module.Module
import org.koin.dsl.module

val coreCommonAndroidModule: Module = module {
    includes(resourcesAndroidModule)

    includes(coreCommonModule)

    includes(contactModule)

    includes(cameraModule)
}
