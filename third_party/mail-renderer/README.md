# Android mail renderer

The app loads `app/libs/blitz-android-host.aar`. The accompanying `source.tar.gz` contains the source at local fork commit `5e402fab620d2d151d47bd22b4482f1163c18262`, including Cargo.lock, the Android wrapper, build script and third-party licenses. The archive is a development input and is outside the Android source sets. Extract it and follow the Android library instructions in its README to rebuild with Android NDK r27d, the Android 28 platform jar and jsoup 1.24.1.

The AAR is 3,174,513 bytes with SHA-256 `737183b6ee6d3ea34debbc3f455ae33e46b3dd082bedab70463aa9beea4455ad`. Its ZIP entries total 7,067,344 bytes uncompressed, including the 44,794-byte classes.jar. The compressed column reports each native library's DEFLATE entry in this AAR. APK packaging can store native libraries uncompressed.

| Android ABI | Native library bytes | Compressed bytes |
| --- | ---: | ---: |
| arm64-v8a | 1,852,320 | 836,145 |
| armeabi-v7a | 1,045,620 | 587,264 |
| x86_64 | 1,953,312 | 814,618 |
| x86 | 2,170,888 | 894,159 |
