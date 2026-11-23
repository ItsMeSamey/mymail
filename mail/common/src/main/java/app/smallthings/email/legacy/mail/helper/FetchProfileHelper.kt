package app.smallthings.email.legacy.mail.helper

import app.smallthings.email.legacy.mail.FetchProfile

fun fetchProfileOf(vararg items: FetchProfile.Item): FetchProfile {
    return FetchProfile().apply {
        for (item in items) {
            add(item)
        }
    }
}
