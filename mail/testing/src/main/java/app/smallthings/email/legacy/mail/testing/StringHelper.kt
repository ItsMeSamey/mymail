package app.smallthings.email.legacy.mail.testing

fun String.crlf() = replace("\n", "\r\n")

fun String.removeLineBreaks() = replace(Regex("""\r|\n"""), "")
