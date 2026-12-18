//! Explicit safe formatting for values included in Mail diagnostics.
//!
//! Derive [`PiiSafe`] on structured values, declaring which fields are masked
//! or hidden. Strings are rendered unchanged: their presence in an exposed
//! field is a declaration that the contents are safe to log. An arbitrary
//! `Debug` or `Display` implementation is not a substitute for this contract.

#![no_std]
#![doc = include_str!("../tests/contracts.md")]

extern crate alloc;
extern crate self as mail_pii;
#[cfg(feature = "std")]
extern crate std;

use alloc::borrow::{Cow, ToOwned};
use alloc::boxed::Box;
use alloc::collections::{BTreeMap, BTreeSet, LinkedList, VecDeque};
use alloc::rc::Rc;
use alloc::string::String;
#[cfg(target_has_atomic = "ptr")]
use alloc::sync::Arc;
use alloc::vec::Vec;
use core::fmt::{self, Write};
#[cfg(feature = "std")]
use core::hash::BuildHasher;
#[cfg(feature = "std")]
use std::collections::{HashMap, HashSet};

pub use mail_pii_derive::PiiSafe;

pub const MASKED: &str = "<sensitive>";

/// A value with an explicitly PII-safe representation.
///
/// Implementors must not reveal sensitive fields, including through nested
/// formatting. Set `HAS_PII` when this or a contained type carries PII.
pub trait PiiSafeValue {
    /// This or a contained type declares PII.
    const HAS_PII: bool;

    /// This value directly represents a marked type. References and nullable
    /// or ownership wrappers preserve this flag; collections do not.
    const MARKED: bool = false;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result;
}

/// Marker for types that explicitly declare PII.
pub trait HasPii: PiiSafeValue {}

/// View a safe value as either `Display` or `Debug`, without allocation.
pub struct Safe<'a, T: ?Sized>(pub &'a T);

impl<T: PiiSafeValue + ?Sized> fmt::Display for Safe<'_, T> {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        self.0.fmt_pii(formatter)
    }
}

impl<T: PiiSafeValue + ?Sized> fmt::Debug for Safe<'_, T> {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        self.0.fmt_pii(formatter)
    }
}

macro_rules! scalar {
    ($($type:ty),+ $(,)?) => {$(
        impl PiiSafeValue for $type {
            const HAS_PII: bool = false;

            fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                fmt::Display::fmt(self, formatter)
            }
        }
    )+};
}

scalar!(str, String, char, bool, i8, i16, i32, i64, i128, isize, u8, u16, u32, u64, u128, usize);

impl PiiSafeValue for () {
    const HAS_PII: bool = false;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("kotlin.Unit")
    }
}

// Kotlin's Float and Double presentation uses a fractional digit and an
// uppercase exponent outside its decimal range. Normalize the exponent
// formatting without allocating an intermediate String.
struct Exponent<'a, 'b> {
    formatter: &'a mut fmt::Formatter<'b>,
    saw_fraction: bool,
}

impl Write for Exponent<'_, '_> {
    fn write_str(&mut self, value: &str) -> fmt::Result {
        if !self.saw_fraction {
            let mantissa = value.split_once('E').map_or(value, |(mantissa, _)| mantissa);
            self.saw_fraction = mantissa.contains('.');
            if !self.saw_fraction {
                if let Some((mantissa, exponent)) = value.split_once('E') {
                    self.formatter.write_str(mantissa)?;
                    self.formatter.write_str(".0E")?;
                    self.saw_fraction = true;
                    return self.formatter.write_str(exponent);
                }
            }
        }
        self.formatter.write_str(value)
    }
}

macro_rules! float {
    ($($type:ty),+ $(,)?) => {$(
        impl PiiSafeValue for $type {
            const HAS_PII: bool = false;

            fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                if self.is_nan() {
                    return formatter.write_str("NaN");
                }
                if self.is_infinite() {
                    return formatter.write_str(if self.is_sign_negative() { "-Infinity" } else { "Infinity" });
                }
                let magnitude = self.abs();
                if magnitude != 0.0 && !(0.001..10_000_000.0).contains(&magnitude) {
                    return write!(Exponent { formatter, saw_fraction: false }, "{self:E}");
                }
                // Debug on these concrete scalar types retains `.0`; no
                // caller-defined formatter can be invoked by this branch.
                write!(formatter, "{self:?}")
            }
        }
    )+};
}

float!(f32, f64);

macro_rules! transparent {
    ($($type:ty),+ $(,)?) => {$(
        impl<T: PiiSafeValue + ?Sized> PiiSafeValue for $type {
            const HAS_PII: bool = T::HAS_PII;
            const MARKED: bool = T::MARKED;

            fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                T::fmt_pii(self, formatter)
            }
        }
    )+};
}

transparent!(&T, &mut T, Box<T>, Rc<T>);
#[cfg(target_has_atomic = "ptr")]
transparent!(Arc<T>);

impl<T: PiiSafeValue + ToOwned + ?Sized> PiiSafeValue for Cow<'_, T> {
    const HAS_PII: bool = T::HAS_PII;
    const MARKED: bool = T::MARKED;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        T::fmt_pii(self, formatter)
    }
}

impl<T: PiiSafeValue> PiiSafeValue for Option<T> {
    const HAS_PII: bool = T::HAS_PII;
    const MARKED: bool = T::MARKED;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Some(value) => value.fmt_pii(formatter),
            None => formatter.write_str("null"),
        }
    }
}

fn sequence<'a, T: PiiSafeValue + 'a>(
    values: impl IntoIterator<Item = &'a T>,
    formatter: &mut fmt::Formatter<'_>,
) -> fmt::Result {
    formatter.write_str("[")?;
    for (index, value) in values.into_iter().enumerate() {
        if index != 0 {
            formatter.write_str(", ")?;
        }
        value.fmt_pii(formatter)?;
    }
    formatter.write_str("]")
}

macro_rules! sequences {
    ($($type:ty),+ $(,)?) => {$(
        impl<T: PiiSafeValue> PiiSafeValue for $type {
            const HAS_PII: bool = T::HAS_PII;

            fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                sequence(self, formatter)
            }
        }
    )+};
}

sequences!([T], Vec<T>, VecDeque<T>, LinkedList<T>, BTreeSet<T>);

impl<T: PiiSafeValue, const N: usize> PiiSafeValue for [T; N] {
    const HAS_PII: bool = T::HAS_PII;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        sequence(self.as_slice(), formatter)
    }
}

#[cfg(feature = "std")]
impl<T: PiiSafeValue, S: BuildHasher> PiiSafeValue for HashSet<T, S> {
    const HAS_PII: bool = T::HAS_PII;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        sequence(self, formatter)
    }
}

fn map<'a, K: PiiSafeValue + 'a, V: PiiSafeValue + 'a>(
    entries: impl IntoIterator<Item = (&'a K, &'a V)>,
    formatter: &mut fmt::Formatter<'_>,
) -> fmt::Result {
    formatter.write_str("{")?;
    for (index, (key, value)) in entries.into_iter().enumerate() {
        if index != 0 {
            formatter.write_str(", ")?;
        }
        key.fmt_pii(formatter)?;
        formatter.write_str("=")?;
        value.fmt_pii(formatter)?;
    }
    formatter.write_str("}")
}

impl<K: PiiSafeValue, V: PiiSafeValue> PiiSafeValue for BTreeMap<K, V> {
    const HAS_PII: bool = K::HAS_PII || V::HAS_PII;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        map(self, formatter)
    }
}

#[cfg(feature = "std")]
impl<K: PiiSafeValue, V: PiiSafeValue, S: BuildHasher> PiiSafeValue for HashMap<K, V, S> {
    const HAS_PII: bool = K::HAS_PII || V::HAS_PII;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        map(self, formatter)
    }
}

macro_rules! tuple {
    ($head:ident : $first:tt $(, $tail:ident : $rest:tt)*) => {
        impl<$head: PiiSafeValue, $($tail: PiiSafeValue),*> PiiSafeValue for ($head, $($tail,)*) {
            const HAS_PII: bool = $head::HAS_PII $(|| $tail::HAS_PII)*;

            fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                formatter.write_str("(")?;
                self.$first.fmt_pii(formatter)?;
                $(
                    formatter.write_str(", ")?;
                    self.$rest.fmt_pii(formatter)?;
                )*
                formatter.write_str(")")
            }
        }
    };
}

tuple!(A: 0);
tuple!(A: 0, B: 1);
tuple!(A: 0, B: 1, C: 2);
tuple!(A: 0, B: 1, C: 2, D: 3);
