//! Exercise the actual exported derive and diagnostic adapters across a crate boundary.
#![allow(dead_code)]

use mail_pii::{HasPii, PiiSafe, PiiSafeValue, Safe};
use std::collections::BTreeMap;

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Address {
    #[pii(mask)]
    value: String,
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct DirectEnvelope {
    from: Address,
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct ContainerEnvelope {
    #[pii(nested)]
    from: BTreeMap<String, Vec<Address>>,
}

#[derive(PiiSafe)]
struct PublicCoordinates {
    row: u32,
    column: u32,
}

#[derive(PiiSafe)]
struct PublicEnvelope {
    points: Vec<PublicCoordinates>,
}

fn require_pii<T: HasPii>(_: &T) {}

#[test]
fn marked_property_makes_direct_and_explicit_nested_envelopes_safe() {
    let inner = || Address { value: "synthetic-private@example.invalid".into() };
    let direct = DirectEnvelope { from: inner() };
    let nested = ContainerEnvelope { from: BTreeMap::from([("sender".into(), vec![inner()])]) };
    require_pii(&direct);
    require_pii(&nested);
    assert_eq!(
        format!("{}", Safe(&direct)),
        "DirectEnvelope(from = Address(value = <sensitive>))",
    );
    let expected = "ContainerEnvelope(from = {sender=[Address(value = <sensitive>)]})";
    assert_eq!(format!("{:?}", Safe(&nested)), expected);
    assert_eq!(format!("{nested:?}"), expected);
    assert_eq!(format!("{nested}"), expected);
    assert!(<BTreeMap<String, Vec<Address>> as PiiSafeValue>::HAS_PII);
    assert!(<Option<Box<Address>> as PiiSafeValue>::HAS_PII);
}

#[test]
fn non_pii_fields_and_containers_still_format() {
    let value = PublicEnvelope {
        points: vec![PublicCoordinates { row: 5, column: 7 }],
    };
    assert_eq!(format!("{}", Safe(&value)), "PublicEnvelope(points = [PublicCoordinates(row = 5, column = 7)])");
    assert!(!<PublicEnvelope as PiiSafeValue>::HAS_PII);
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct HiddenGeneric<T> {
    id: u64,
    #[pii(hide)]
    password: T,
}

#[test]
fn hidden_generic_needs_no_formatter() {
    struct NoFormatter;
    let value = HiddenGeneric { id: 42, password: NoFormatter };
    assert_eq!(format!("{}", Safe(&value)), "HiddenGeneric(id = 42, +1 hidden properties)");
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct RecursiveAddress {
    #[pii(mask)]
    value: String,
    #[pii(nested)]
    next: Option<Box<RecursiveAddress>>,
}

#[test]
fn explicitly_nested_recursion_formats_finite_trees() {
    let value = RecursiveAddress {
        value: "private-first".into(),
        next: Some(Box::new(RecursiveAddress {
            value: "private-second".into(),
            next: None,
        })),
    };
    assert_eq!(
        format!("{}", Safe(&value)),
        "RecursiveAddress(value = <sensitive>, next = RecursiveAddress(value = <sensitive>, next = null))",
    );
}

#[derive(PiiSafe)]
struct GenericEnvelope<T> {
    payload: Option<T>,
}

#[test]
fn ordinary_generic_instantiations_remain_usable() {
    let value = GenericEnvelope { payload: Some(7u64) };
    assert_eq!(format!("{}", Safe(&value)), "GenericEnvelope(payload = 7)");
}
