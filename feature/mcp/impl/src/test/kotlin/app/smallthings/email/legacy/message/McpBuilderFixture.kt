package app.smallthings.email.legacy.message

import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.mail.BoundaryGenerator
import app.smallthings.email.legacy.mail.internet.MessageIdGenerator

/** Same-package bridge to the existing test constructor; actual builder and MIME code. */
fun mcpBuilderFixture(settings: GeneralSettingsManager, resources: CoreResourceProvider): MessageBuilder =
    SimpleMessageBuilder(MessageIdGenerator.getInstance(), BoundaryGenerator.getInstance(), resources, settings) { it }
