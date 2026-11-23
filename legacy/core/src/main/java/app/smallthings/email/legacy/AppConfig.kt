package app.smallthings.email.legacy

interface AppConfig {
    val componentsToDisable: List<Class<*>>
}

class DefaultAppConfig(
    override val componentsToDisable: List<Class<*>>,
) : AppConfig
