# Android mail renderer

The app loads `app/libs/blitz-android-host.aar`. The accompanying `source.tar.gz` contains the source at local fork commit `9e1a6c45c343be08e051980772dafd5b23e4d181`, including Cargo.lock, the Android wrapper, build script and third-party licenses. The archive is a development input and is outside the Android source sets. Extract it and follow the Android library instructions in its README to rebuild with Android NDK r27d, the Android 28 platform jar and jsoup 1.24.1.

The AAR is 3,174,418 bytes with SHA-256 `e57ca65590f9a694f17a59094ddedc47c90083739b046087be27c768431b8266`. Its ZIP entries total 7,066,896 bytes uncompressed, including the 44,794-byte classes.jar. The compressed column reports each native library's DEFLATE entry in this AAR. APK packaging can store native libraries uncompressed.

| Android ABI | Native library bytes | Compressed bytes |
| --- | ---: | ---: |
| arm64-v8a | 1,852,224 | 836,166 |
| armeabi-v7a | 1,045,556 | 587,277 |
| x86_64 | 1,953,152 | 814,588 |
| x86 | 2,170,760 | 894,080 |
