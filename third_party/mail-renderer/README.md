# Android mail renderer

Mail loads `app/libs/blitz-android-host.aar`. Its source archive, `third_party/mail-renderer/source.tar.gz`, includes the Android host, Rust source, vendored Stylo, Cargo.lock and upstream build instructions. The source starts at fork revision `5e402fab620d2d151d47bd22b4482f1163c18262` and includes Mail's Android changes for text selection, image accessibility, bounded background decoding, theme-aware HTML layout and unsupported HTML. The Android host also avoids a redundant view for eligible plain paragraphs and can reuse a matching staged plain document when the reader opens it. When a table cell contains a nested table, the Android host reuses repeated intrinsic measurements during the same layout pass. The table row still measures the cell with its resolved column widths. The compact reader can also recognize a retained multirow cell during color projection, defer local gradients and fully transparent authored sections to the extended renderer, and adjust authored text against its painted surface. A missing native library or a rejected native document returns control to the reader. For verified paragraph-only block flow, the host collapses adjacent vertical margins and respects the first paragraph's layout mode. The archive SHA-256 is `16b65eea2a5a80339cc01db1ebd485c0be28a9d13325fff685aee510715179ea`.

Follow the archive's Android build instructions with Android NDK r27d, the Android 28 platform jar and jsoup 1.24.1 for a complete build. For this Java-only update, the Android classes were compiled from the included sources using the producer's javac options. The four Rust binaries match the previous verified build at the fork revision above. The app bundles the renderer's license texts and source locations in `assets/legal/mail-renderer-NOTICES.txt`.

The AAR is 3,188,116 bytes with SHA-256 `10808d2326e4ddba43c70d75d8dbdb0c700eff65bf6261520d0d4f87f60a21bf`. Its entries total 7,088,389 bytes uncompressed, including the 65,839-byte classes.jar. The compressed column reports DEFLATE sizes inside the AAR. Android can store native libraries uncompressed in an APK.

| Android ABI | Native library bytes | Compressed bytes |
| --- | ---: | ---: |
| arm64-v8a | 1,852,320 | 833,953 |
| armeabi-v7a | 1,045,620 | 585,931 |
| x86 | 2,170,888 | 892,927 |
| x86_64 | 1,953,312 | 813,936 |
