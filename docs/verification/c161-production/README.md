# C161 production packaging

The cloud build used Email commit `75c9bba03148f5b8819b5e39c19a8916f5db350b`, tree `a261beaedbcdbd4ca1bd6f0b76e4185801be35f9`, and Native UI commit `416229b3cbc62a1c03affe50f4ae6197e8cf8507`. Build inputs matched before and after the build, and the source checkout stayed clean.

| Artifact identity | Value |
| --- | --- |
| Variant | FossDebug with `unsignedDebug=true` and `optimizeDebug=true` |
| Application ID | `app.smallthings.email.debug` |
| Version | `0.1.0`, code `4` |
| Compact unsigned APK | 13,544,958 bytes |
| Compact unsigned APK SHA-256 | `36f27e7bf61756d47ba3983bd9235aa075e782857b52ab1a5b7b2700ac5b2f83` |
| Decoded APK payload SHA-256 | `83038d2e8adbcad3c5ae10466e67ff59a6aec30799d066b209384fc36ffe98f7` |

One Gradle 9.7.0 worker on JDK 21 ran `:app-email:assembleFossDebug` and `:app-email:writeEmailRuntimeArtifactInventory`. R8 minification, resource shrinking, and packaging ran in that graph. The 16 KiB alignment check passed. The aligned copy preserved all 767 compressed and decoded ZIP entries.

The package and version match the retained C160 installation record. The two manifests match after resolving resource IDs against each APK. Four label IDs changed while their resource names matched. The launcher resources, OAuth callbacks, and embedded dependency notices passed static checks. The APK was unsigned at the end of this build.

The [Archive qualification](../c161-archive/README.md) contains the existing 51 passing host tests, 32 PNGs, and four geometry files. Packaging verified their evidence seal before and after the build. The packaging graph ran no tests.

## Delivery

The application source was published on main by fast-forward at `75c9bba03148f5b8819b5e39c19a8916f5db350b`. CM signed the 13,550,202-byte APK with the existing certificate, SHA-256 `2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987`. The signed APK SHA-256 is `371b8687af9f2acb13a1e38a409b6add9abc9fafd38bbea81366abe8534ffe26`. Its 767 decoded entries matched the cloud APK payload hash above.

The original installation and independent readback both exited 0. Their final output cursors were 83 and 740 respectively; both were drained to closed empty pages, and the device claim was explicitly released. Readback confirmed the signed APK identity and matching app ID, version, data-container IDs and UIDs, first-install timestamp, and permission digest. The checks covered container identity. App data contents were unexamined.

Delivery did not launch or operate the app UI, access provider credentials, or attempt provider validation. Physical-device rendering performance, spoken accessibility behavior, and provider consent remain unverified.

The remaining physical checks need a currently authorized test-device path and an admitted window. CM is reserved for final installation; DC/RD access remains stopped, and emulator use is not authorized. The historical visual-test signing mismatch must also be resolved without replacing or clearing another installation. An idle CM claim therefore does not qualify foreground testing. Provider validation separately needs compatible client/redirect authorization and any required private sign-in and consent. This delivery did not change those dependencies.

[Independent delivery review](council.md) · [Sanitized delivery record](delivery.json) · [Checksums](SHA256SUMS)
