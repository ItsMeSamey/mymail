package app.smallthings.email.compat.autodiscovery.api

interface AutoDiscoveryRegistry {
    fun getAutoDiscoveries(): List<AutoDiscovery>
}
