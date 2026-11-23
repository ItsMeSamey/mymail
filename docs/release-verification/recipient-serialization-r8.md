# Recipient serialization and optimized-build verification

Source snapshot: `4268637ef7d393faaec39db6086408667bb7b2f6`.
The narrow compatibility rules are applied in source. The historical unminified
ART compatibility probe passed; the final optimized APK proof remains pending.

## Current retention rules

`app-email/proguard-rules.pro` retains the compatibility surface used by saved
recipient state:

- The private `Recipient` serialization hooks and the complete serialized
  `Recipient` class shape, including its descriptor classes.
- The `Address` class name and its serialized `serialVersionUID`, `address` and
  `personal` fields. Unrelated methods can still be optimized.
- The `RecipientCryptoStatus` enum and its members.
- The class names of `TokenCompleteTextView.SavedState` and `CharacterTokenizer`,
  alongside the existing Parcelable creator rules.

The earlier two-hook-only patch is historical evidence. It does not describe
the current retention rules or establish optimized-build compatibility by itself.

## Existing bounded evidence

The diagnostic report at
`build/release-serialization-compatibility-stage/diagnostic-unminified/run3/report.json`
has SHA-256 `9f325fa859b9517d21c488978367423f593bc4679f266b825eb834a9e1be18b1`.
It records a successful old-producer to unminified-consumer ART round trip:

- Producer APK: `f50bf815f3ab21d1cf1d7c351004c3dc738300601e6ff72650b0b859d8b89be7`.
- Unminified consumer APK: `897fe137089cdef55f702b296bf5c2112319f922785a2183d57dda223e1aada5`.
- Eight recipient cases cover photo/null-photo values and all four crypto states.
- The nested Bundle/Parcel lane checks saved-state and tokenizer fields.

This verifies those serialized payloads for that exact pair. It does not verify
R8 output, activity recreation, the actual composer view lifecycle or the new
integrated source build.

## Remaining optimized gate

Build on RD using the supported task-local JDK 21 and the workflow in `AGENTS.md`:

```sh
./gradlew -PunsignedDebug=true -PoptimizeDebug=true :app-email:assembleFossDebug
```

`optimizeDebug=true` enables debug shrinking and minification. `-Pminify=true`
alone is not the optimized-debug switch. The visual harness is unminified and
cannot substitute for the optimized consumer.

For the resulting exact APK and mapping, check the retained serialized names,
fields, hooks and enum values. Restore the unchanged old producer payloads
through the optimized consumer, including the nested Parcel/Bundle lane;
do not repair payloads or substitute model classes. Separately exercise the
actual composer saved-state lifecycle with synthetic data on the physical device.

Keep signing keys on CM. Hash-verify the transferred unsigned APK, sign with the
existing key and complete artifact/update compatibility checks before updating
the personal app. Preserve its data. Report the exact artifact hashes and
individual checks; the unminified pass is not an optimized pass.

See [current fork status](../verification/current-fork-status.md) for the broader
source snapshot and remaining validation limits.
