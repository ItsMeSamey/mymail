package app.smallthings.email.legacy.mail.internet

class MimeHeaderParserException(message: String, val errorIndex: Int = -1) : RuntimeException(message)
