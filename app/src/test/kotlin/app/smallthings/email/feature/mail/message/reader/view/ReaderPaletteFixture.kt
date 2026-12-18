package app.smallthings.email.legacy.view

import org.smallthingz.ui.NativeReaderPalette

/** Fixed Material fixtures used to exercise arbitrary reader colors independently of the OS. */
internal fun readerPaletteFixture(dark: Boolean): NativeReaderPalette =
    if (dark) NativeReaderPalette(
        0xff141218.toInt(), 0xffe6e0e9.toInt(), 0xffe6e0e9.toInt(), 0xffcac4d0.toInt(),
        0xff49454f.toInt(), 0xffd0bcff.toInt(), 0xffefb8c8.toInt(), 255,
    ) else NativeReaderPalette(
        0xfffef7ff.toInt(), 0xff1d1b20.toInt(), 0xff1d1b20.toInt(), 0xff49454f.toInt(),
        0xffcac4d0.toInt(), 0xff6750a4.toInt(), 0xff7d5260.toInt(), 255,
    )
