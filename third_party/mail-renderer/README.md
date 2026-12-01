# Android mail renderer

Mail loads `app/libs/blitz-android-host.aar`. Its source archive, `third_party/mail-renderer/source.tar.gz`, includes the Android host, Rust source, vendored Stylo, Cargo.lock and upstream build instructions. The source starts at fork revision `5e402fab620d2d151d47bd22b4482f1163c18262` and includes Mail's Android changes for text selection, image accessibility, bounded background decoding, theme-aware HTML layout and unsupported HTML. The Android host also avoids a redundant view for eligible plain paragraphs and can reuse a matching staged plain document when the reader opens it. When a table cell contains a nested table, the Android host reuses repeated intrinsic measurements during the same layout pass. The table row still measures the cell with its resolved column widths. The archive SHA-256 is `d89d7a8449eca2c072224a8f889da420944c642e0a5bf7ebbc3233869988b5d5`.

Follow the archive's Android build instructions with Android NDK r27d, the Android 28 platform jar and jsoup 1.24.1 for a complete build. For this Java-only update, the Android classes were compiled from the included sources using the producer's javac options. The four Rust binaries match the previous verified build at the fork revision above. The app bundles the renderer's license texts and source locations in `assets/legal/mail-renderer-NOTICES.txt`.

The AAR is 3,184,437 bytes with SHA-256 `eebb8e0a7497ae91cadf678fa39282d5d6cd455f0441a747bdffa051c74cec8e`. Its entries total 7,084,477 bytes uncompressed, including the 61,927-byte classes.jar. The compressed column reports DEFLATE sizes inside the AAR. Android can store native libraries uncompressed in an APK.

| Android ABI | Native library bytes | Compressed bytes |
| --- | ---: | ---: |
| arm64-v8a | 1,852,320 | 833,953 |
| armeabi-v7a | 1,045,620 | 585,931 |
| x86 | 2,170,888 | 892,927 |
| x86_64 | 1,953,312 | 813,936 |
