package app.smallthings.email.compat.backend.demo

import java.util.UUID

internal object DemoHelper {
    fun createNewServerId() = UUID.randomUUID().toString()
}
