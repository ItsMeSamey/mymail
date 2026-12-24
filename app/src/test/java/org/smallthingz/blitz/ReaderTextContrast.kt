package org.smallthingz.blitz

import app.smallthings.email.backend.MailNativeLibrary

/** Keep the original JNI names for the Rust contrast regression fixtures. */
internal object ReaderTextContrast {
    init { MailNativeLibrary.load() }

    @JvmStatic external fun over(color: Int, backing: Int): Int
    @JvmStatic external fun foreground(ink: Int, backing: Int): Int
}
