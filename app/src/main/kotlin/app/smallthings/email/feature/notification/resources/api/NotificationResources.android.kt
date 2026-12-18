package app.smallthings.email.feature.notification.resources.api

import android.content.Context
import org.koin.core.context.GlobalContext

suspend fun getString(resource: StringResource, vararg formatArgs: Any): String =
    GlobalContext.get().get<Context>().notificationString(resource, *formatArgs)

suspend fun getPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String = GlobalContext.get().get<Context>().notificationPluralString(resource, quantity, *formatArgs)

/** Resolve using this context so an Activity's selected locale is respected. */
fun Context.notificationString(resource: StringResource, vararg formatArgs: Any): String =
    if (formatArgs.isEmpty()) getString(resource.id)
    else getString(resource.id, *formatArgs)

fun Context.notificationPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String = if (formatArgs.isEmpty()) resources.getQuantityString(resource.id, quantity)
else resources.getQuantityString(resource.id, quantity, *formatArgs)
