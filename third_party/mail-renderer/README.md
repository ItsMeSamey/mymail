# Android mail renderer

The app loads `app/libs/blitz-android-host.aar`. The accompanying `source.tar.gz` contains the source at local fork commit `750a86b79722c1eead1d1aac397a68a1aa423ee9`, including Cargo.lock, the Android wrapper, build script and third-party licenses. The archive is a development input and is outside the Android source sets. Extract it and follow the Android library instructions in its README to rebuild with Android NDK r27d, the Android 28 platform jar and jsoup 1.24.1.

The AAR is 3,173,319 bytes with SHA-256 `2d8999321fa751806b0f9632880f0258baeb03fffc67091caee2b157b02b173a`. The compressed column reports each native library's DEFLATE entry in this AAR. APK packaging can store native libraries uncompressed.

| Android ABI | Native library bytes | Compressed bytes |
| --- | ---: | ---: |
| arm64-v8a | 1,852,224 | 836,166 |
| armeabi-v7a | 1,045,556 | 587,277 |
| x86_64 | 1,953,152 | 814,588 |
| x86 | 2,170,760 | 894,080 |
