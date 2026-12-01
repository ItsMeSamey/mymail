# Android mail renderer

Mail loads `app/libs/blitz-android-host.aar`. Its source archive, `third_party/mail-renderer/source.tar.gz`, includes the Android host, Rust source, vendored Stylo, Cargo.lock and upstream build instructions. The source starts at fork revision `5e402fab620d2d151d47bd22b4482f1163c18262` and includes Mail's Android changes for text selection, image accessibility, bounded background decoding, theme-aware HTML layout and unsupported HTML. The Android host also avoids a redundant view for eligible plain paragraphs and can reuse a matching staged plain document when the reader opens it. The archive SHA-256 is `7363c958c6e96bb6b2391bdf289d7570d47108916c6aaeaf27502da63ab91dfc`.

Follow the archive's Android build instructions with Android NDK r27d, the Android 28 platform jar and jsoup 1.24.1 for a complete build. For this Java-only update, the Android classes were compiled from the included sources using the producer's javac options. The four Rust binaries match the previous verified build at the fork revision above. The app bundles the renderer's license texts and source locations in `assets/legal/mail-renderer-NOTICES.txt`.

The AAR is 3,181,915 bytes with SHA-256 `0050796e0960441d3be00f82a585697fe28c493c525e3d7b09ed5b302cc48b39`. Its entries total 7,081,668 bytes uncompressed, including the 59,118-byte classes.jar. The compressed column reports DEFLATE sizes inside the AAR. Android can store native libraries uncompressed in an APK.

| Android ABI | Native library bytes | Compressed bytes |
| --- | ---: | ---: |
| arm64-v8a | 1,852,320 | 833,953 |
| armeabi-v7a | 1,045,620 | 585,931 |
| x86 | 2,170,888 | 892,927 |
| x86_64 | 1,953,312 | 813,936 |
