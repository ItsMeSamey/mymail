//! Portable charset label grammar. Host codecs and stream ownership remain native
//! to the platform; Rust owns the legacy fallback order and carrier requests.
const ISO_CARRIER_SUFFIX: &str = "-iso-2022-jp-2007";
const SHIFT_CARRIER_SUFFIX: &str = "-shift_jis-2007";
pub const ISO_SUFFIX: &[u8] = ISO_CARRIER_SUFFIX.as_bytes();
pub const SHIFT_SUFFIX: &[u8] = SHIFT_CARRIER_SUFFIX.as_bytes();
const DEFAULT_ALIAS: &str = "us-ascii";
const ZERO_ALIAS: &str = "0";
const CP932_ALIAS: &str = "cp932";
const CARRIER_SHIFT: &str = "shift_jis";
const CARRIER_ISO: &str = "iso-2022-jp";

/// One immutable descriptor for the JVM's direct platform path. Keep ordinary
/// label normalization and the platform codec call outside the JNI round trip.
pub const DESCRIPTOR: [&str; 8] = [
    DEFAULT_ALIAS, ZERO_ALIAS, CP932_ALIAS, CARRIER_SHIFT, CARRIER_ISO,
    "x-", ISO_CARRIER_SUFFIX, SHIFT_CARRIER_SUFFIX,
];

pub fn same<T: Copy + From<u8> + PartialEq>(units: &[T], label: &[u8]) -> bool {
    units.iter().copied().eq(label.iter().copied().map(T::from))
}

pub fn alias<T: Copy + From<u8> + PartialEq>(label: Option<&[T]>) -> Option<&'static str> {
    match label {
        None => Some(DEFAULT_ALIAS),
        Some(label) if same(label, ZERO_ALIAS.as_bytes()) => Some(DEFAULT_ALIAS),
        Some(label) if same(label, CP932_ALIAS.as_bytes()) => Some(CARRIER_SHIFT),
        _ => None,
    }
}

pub fn variant_stem<'a, T: Copy + From<u8> + PartialEq>(label: &'a [T], suffix: &[u8]) -> Option<&'a [T]> {
    let end = label.len().checked_sub(suffix.len())?;
    if end <= 2 || !same(&label[..2], b"x-") || !same(&label[end..], suffix) { return None; }
    Some(&label[2..end])
}

#[derive(Clone, Copy, Default)]
pub struct Shape {
    pub iso: bool,
    pub shift: bool,
    pub iphone: bool,
    pub koi8_u: bool,
    pub numbered_iso_prefix: bool,
}

pub trait Platform {
    type Label: Copy;
    type Error;
    fn shape(&mut self, label: Self::Label) -> Result<Shape, Self::Error>;
    fn supports(&mut self, label: Self::Label, strict: bool) -> Result<bool, Self::Error>;
    fn wrap_iso(&mut self) -> Result<(), Self::Error>;
    fn iso_to_shift_label(&mut self, label: Self::Label) -> Result<Self::Label, Self::Error>;
    fn number_matches(&mut self, label: Self::Label) -> Result<bool, Self::Error>;
    fn ascii(&mut self, label: &'static str) -> Result<Self::Label, Self::Error>;
    fn log_fallback(&mut self, old: Self::Label, new: Self::Label) -> Result<(), Self::Error>;
}

pub fn android_read<P: Platform>(platform: &mut P, mut label: P::Label, checked_unsupported: bool)
    -> Result<(P::Label, bool), P::Error>
{
    let mut needs_probe = !checked_unsupported;
    let mut shape = platform.shape(label)?;
    if shape.iso && !platform.supports(label, true)? {
        platform.wrap_iso()?;
        label = platform.iso_to_shift_label(label)?;
        shape = platform.shape(label)?;
        needs_probe = true;
    }
    let mut iphone = false;
    if shape.shift && !platform.supports(label, true)? {
        iphone = shape.iphone;
        label = platform.ascii("shift_jis")?;
        shape = Shape::default();
        needs_probe = true;
    }
    if !needs_probe || !platform.supports(label, false)? {
        let fallback = if shape.koi8_u { Some("koi8-r") }
        else if shape.numbered_iso_prefix && platform.number_matches(label)? { Some("iso-2022-jp") }
        else { None };
        if let Some(fallback) = fallback {
            let next = platform.ascii(fallback)?;
            platform.log_fallback(label, next)?;
            if platform.supports(next, false)? { return Ok((next, iphone)); }
        }
        label = platform.ascii("US-ASCII")?;
    }
    Ok((label, iphone))
}

#[test]
fn android_read_does_not_wrap_supported_variants_and_reuses_checked_labels() {
    use alloc::vec::Vec;
    struct Host { supports: &'static [bool], trace: Vec<(&'static str, &'static str)> }
    impl Platform for Host {
        type Label = &'static str;
        type Error = ();
        fn shape(&mut self, label: Self::Label) -> Result<Shape, ()> {
            let iso = variant_stem(label.as_bytes(), ISO_SUFFIX);
            let shift = variant_stem(label.as_bytes(), SHIFT_SUFFIX);
            Ok(Shape { iso: iso.is_some(), shift: shift.is_some(), iphone: shift == Some(&b"iphone"[..]),
                koi8_u: label == "koi8-u", numbered_iso_prefix: label.starts_with("iso-2022-jp-") })
        }
        fn supports(&mut self, label: Self::Label, strict: bool) -> Result<bool, ()> {
            self.trace.push((if strict { "strict" } else { "safe" }, label));
            let (&value, tail) = self.supports.split_first().ok_or(())?;
            self.supports = tail;
            Ok(value)
        }
        fn wrap_iso(&mut self) -> Result<(), ()> { self.trace.push(("wrap", "")); Ok(()) }
        fn iso_to_shift_label(&mut self, _: Self::Label) -> Result<Self::Label, ()> { Ok("x-iphone-shift_jis-2007") }
        fn number_matches(&mut self, label: Self::Label) -> Result<bool, ()> {
            self.trace.push(("regex", label));
            Ok(label == "iso-2022-jp-٢")
        }
        fn ascii(&mut self, label: &'static str) -> Result<Self::Label, ()> { Ok(label) }
        fn log_fallback(&mut self, old: Self::Label, _: Self::Label) -> Result<(), ()> {
            self.trace.push(("log", old)); Ok(())
        }
    }

    for (values, input, expected, trace) in [
        (&[true, true][..], "x-iphone-iso-2022-jp-2007", ("x-iphone-iso-2022-jp-2007", false),
            &[("strict", "x-iphone-iso-2022-jp-2007"), ("safe", "x-iphone-iso-2022-jp-2007")][..]),
        (&[false, false, true], "x-iphone-iso-2022-jp-2007", ("shift_jis", true),
            &[("strict", "x-iphone-iso-2022-jp-2007"), ("wrap", ""), ("strict", "x-iphone-shift_jis-2007"), ("safe", "shift_jis")]),
        (&[false, false], "koi8-u", ("US-ASCII", false), &[("safe", "koi8-u"), ("log", "koi8-u"), ("safe", "koi8-r")]),
        (&[false, true], "iso-2022-jp-٢", ("iso-2022-jp", false),
            &[("safe", "iso-2022-jp-٢"), ("regex", "iso-2022-jp-٢"), ("log", "iso-2022-jp-٢"), ("safe", "iso-2022-jp")]),
    ] {
        let mut host = Host { supports: values, trace: Vec::new() };
        assert_eq!(android_read(&mut host, input, false), Ok(expected));
        assert_eq!(host.trace.as_slice(), trace);
        assert!(host.supports.is_empty());
    }
    let mut host = Host { supports: &[true], trace: Vec::new() };
    assert_eq!(android_read(&mut host, "koi8-u", true), Ok(("koi8-r", false)));
    assert_eq!(host.trace.as_slice(), &[("log", "koi8-u"), ("safe", "koi8-r")]);
}
