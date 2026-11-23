package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.legacy.backend.BackendManager

interface ControllerExtension {
    fun init(controller: MessagingController, backendManager: BackendManager, controllerInternals: ControllerInternals)

    interface ControllerInternals {
        fun put(description: String, listener: MessagingListener?, runnable: Runnable)
        fun putBackground(description: String, listener: MessagingListener?, runnable: Runnable)
    }
}
