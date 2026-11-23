package app.smallthings.email.legacy.power

import android.content.Context
import app.smallthings.email.legacy.mail.power.PowerManager
import org.koin.dsl.module

val powerModule = module {
    factory { get<Context>().getSystemService(Context.POWER_SERVICE) as android.os.PowerManager }
    single<PowerManager> { AndroidPowerManager(systemPowerManager = get()) }
}
