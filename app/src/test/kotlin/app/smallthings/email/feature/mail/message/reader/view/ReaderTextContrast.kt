package app.smallthings.email.legacy.view

import app.smallthings.email.backend.MailNativeLibrary

internal object ReaderTextContrast {
    init { MailNativeLibrary.load() }

    @JvmStatic external fun over(color: Int, backing: Int): Int
    @JvmStatic external fun foreground(ink: Int, backing: Int): Int
}
