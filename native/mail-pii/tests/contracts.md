
## Compile-time contracts

Unmarked derived values may not contain PII, directly or inside audited
containers.

```compile_fail
use mail_pii::PiiSafe;

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Address {
    #[pii(mask)]
    value: String,
}

#[derive(PiiSafe)]
struct UnmarkedEnvelope {
    from: Address,
}
```

```compile_fail
use mail_pii::PiiSafe;
use std::collections::BTreeMap;

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Address {
    #[pii(mask)]
    value: String,
}

#[derive(PiiSafe)]
struct UnmarkedEnvelope {
    from: BTreeMap<String, Vec<Address>>,
}
```

A marked type must declare a sensitive field, or expose a member with an
audited PII-safe representation that carries PII.

```compile_fail
use mail_pii::PiiSafe;

#[derive(PiiSafe)]
#[pii(has_pii)]
struct MarkedWithoutSensitiveMember {
    id: u32,
}
```

A custom generic formatter cannot substitute for the audited contract.

```compile_fail
use mail_pii::PiiSafe;

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Address {
    #[pii(mask)]
    value: String,
}

#[derive(Debug)]
struct LeakyEnvelope<T>(T);

#[derive(PiiSafe)]
#[pii(has_pii)]
struct MarkedEnvelope {
    from: LeakyEnvelope<Address>,
}
```

A derived type cannot combine the generated redacting formatter with another
`Debug` implementation.

```compile_fail,E0119
use mail_pii::PiiSafe;

#[derive(PiiSafe)]
#[pii(has_pii)]
struct User {
    #[pii(mask)]
    name: String,
}

impl std::fmt::Debug for User {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.name)
    }
}
```

For generic types, the audit runs when the concrete formatter is instantiated,
even when a container happens to be empty.

```compile_fail
use mail_pii::{PiiSafe, Safe};

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Address {
    #[pii(mask)]
    value: String,
}

#[derive(PiiSafe)]
struct GenericEnvelope<T> {
    from: Vec<T>,
}

let envelope = GenericEnvelope::<Address> { from: Vec::new() };
assert_ne!(format!("{}", Safe(&envelope)), "");
```

An explicit redaction policy still requires the enclosing marker.

```compile_fail
use mail_pii::PiiSafe;

#[derive(PiiSafe)]
struct UnmarkedAddress {
    #[pii(hide)]
    value: String,
}
```
