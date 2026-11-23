package app.smallthings.email.core.android.testing

fun String.removeNewlines(): String = replace("([\\r\\n])".toRegex(), "")
