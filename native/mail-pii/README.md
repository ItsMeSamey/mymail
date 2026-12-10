# PII-safe formatting

This `no_std` + `alloc` crate carries Mail's existing `PiiSafe` formatting policy
into opted-in Rust models. `#[derive(mail_pii::PiiSafe)]` generates both `Debug`
and `Display`. `#[pii(has_pii)]` marks a sensitive type; `#[pii(mask)]` emits
`<sensitive>` without evaluating its field, and `#[pii(hide)]` omits it and adds
the legacy hidden-property count. Mask takes precedence when both are present.
Ordinary fields use `PiiSafeValue`, never an arbitrary `Debug` fallback.

Transparent wrappers retain direct marking. Collections propagate contained PII;
`#[pii(nested)]` explicitly admits recursive safe formatting as a Rust extension.
Concrete checks are eager; generic checks are evaluated when formatting is
instantiated. Retain the dependency name `mail_pii` used by generated paths.

This is not a whole-module compiler lint. Unenrolled structs, handwritten
formatters, direct field logging and serialization are outside its enforcement.
The active Kotlin plugin remains required for Kotlin consumers. Existing
non-formatting models need not gain a diagnostic representation.

The fixture spellings follow the Kotlin contract for masks, hiding, nulls,
ordinary values and collections. Arbitrary hash iteration order and every JVM
floating-point spelling are not guaranteed identical; notably shortest decimal
representations at extreme values can differ. The `std` feature adds hash-map
and hash-set support; the portable backend can use the default `core`/`alloc`
implementation.

Regression and compile-fail examples are source only in this migration; no
compilation or tests have been performed for this crate.
