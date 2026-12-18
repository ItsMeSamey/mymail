#![allow(dead_code)] // Redacted fixture fields deliberately have no formatting trait.

use std::{cell::Cell, collections::{BTreeMap, BTreeSet}};
use mail_pii::{PiiSafe, PiiSafeValue, Safe};

const SECRET: &str = "synthetic-never-render";
const ALICE: &str = "User(name = Alice, email = <sensitive>)";
const JORGE: &str = "User(name = Jorge, email = <sensitive>)";

struct Opaque(&'static str);

#[derive(PiiSafe, PartialEq, Eq, PartialOrd, Ord)]
#[pii(has_pii)]
struct User {
    name: &'static str,
    #[pii(mask)]
    email: &'static str,
}

fn user(name: &'static str) -> User {
    User { name, email: SECRET }
}

#[test]
fn direct_formatters_and_composition_use_redaction() {
    let alice = user("Alice");
    let jorge = user("Jorge");
    assert_eq!(alice.to_string(), ALICE);
    assert_eq!(format!("{alice:?}"), ALICE);
    assert_eq!(format!("{alice:#?}"), ALICE);
    assert_eq!(format!("{alice}"), ALICE);
    assert_eq!("User: ".to_owned() + &alice.to_string(), format!("User: {ALICE}"));
    assert_eq!(format!("{alice}, {jorge}, {}", Safe(&"plain")), format!("{ALICE}, {JORGE}, plain"));
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Account {
    username: &'static str,
    #[pii(hide)]
    hidden: Opaque,
    #[pii(mask)]
    masked: Option<Opaque>,
    count: u32,
    absent: Option<u32>,
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct AllHidden {
    #[pii(hide)]
    list: Vec<Opaque>,
    #[pii(hide)]
    map: BTreeMap<&'static str, Opaque>,
    #[pii(hide)]
    array: [Opaque; 1],
}

#[test]
fn masks_and_hides_never_inspect_the_values() {
    for masked in [None, Some(Opaque(SECRET))] {
        let account = Account {
            username: "fixture", hidden: Opaque(SECRET), masked, count: 42, absent: None,
        };
        assert_eq!(account.to_string(),
            "Account(username = fixture, masked = <sensitive>, count = 42, absent = null, +1 hidden properties)");
    }
    let hidden = AllHidden {
        list: vec![Opaque(SECRET)],
        map: BTreeMap::from([("fixture", Opaque(SECRET))]),
        array: [Opaque(SECRET)],
    };
    assert_eq!(format!("{hidden:?}"), "AllHidden(+3 hidden properties)");
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Arrays {
    #[pii(mask)]
    list: Vec<Opaque>,
    #[pii(mask)]
    map: BTreeMap<&'static str, Opaque>,
    #[pii(mask)]
    array: [Opaque; 1],
    #[pii(mask)]
    private_bytes: [u8; 2],
    words: [&'static str; 2],
    bytes: [i8; 2],
    shorts: [i16; 2],
    ints: [i32; 2],
    longs: [i64; 2],
    floats: [f32; 2],
    doubles: [f64; 2],
}

#[test]
fn arrays_render_contents_only_for_admitted_fields() {
    let arrays = Arrays {
        list: vec![Opaque(SECRET)],
        map: BTreeMap::from([("fixture", Opaque(SECRET))]),
        array: [Opaque(SECRET)],
        private_bytes: [1, 2],
        words: ["alpha", "beta"],
        bytes: [-1, 2],
        shorts: [3, 4],
        ints: [5, 6],
        longs: [7, 8],
        floats: [1.25, 2.5],
        doubles: [3.25, 4.5],
    };
    assert_eq!(arrays.to_string(), concat!(
        "Arrays(list = <sensitive>, map = <sensitive>, array = <sensitive>, private_bytes = <sensitive>, ",
        "words = [alpha, beta], bytes = [-1, 2], shorts = [3, 4], ints = [5, 6], longs = [7, 8], ",
        "floats = [1.25, 2.5], doubles = [3.25, 4.5])"
    ));
}

#[test]
fn containers_keep_shape_and_apply_redaction_to_keys_and_values() {
    assert_eq!(Safe(&vec![user("Alice"), user("Jorge")]).to_string(), format!("[{ALICE}, {JORGE}]"));
    assert_eq!(Safe(&Vec::<User>::new()).to_string(), "[]");
    assert_eq!(Safe(&BTreeSet::from([user("Jorge"), user("Alice")])).to_string(),
        format!("[{ALICE}, {JORGE}]"));
    assert_eq!(Safe(&BTreeMap::from([("alice", user("Alice")), ("jorge", user("Jorge"))])).to_string(),
        format!("{{alice={ALICE}, jorge={JORGE}}}"));
    assert_eq!(Safe(&BTreeMap::from([(user("Alice"), user("Jorge"))])).to_string(),
        format!("{{{ALICE}={JORGE}}}"));
    assert_eq!(Safe(&["a", "b"]).to_string(), "[a, b]");
    assert_eq!(Safe(&BTreeMap::from([("a", 1), ("b", 2)])).to_string(), "{a=1, b=2}");
    assert_eq!(Safe(&[Some(user("Alice")), None]).to_string(), format!("[{ALICE}, null]"));
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Tree {
    #[pii(mask)]
    marker: &'static str,
    #[pii(nested)]
    accounts: BTreeMap<&'static str, Vec<Option<User>>>,
    #[pii(nested)]
    child: Option<Box<Tree>>,
}

#[test]
fn recursive_and_multilevel_fields_use_the_safe_trait() {
    let tree = Tree {
        marker: SECRET,
        accounts: BTreeMap::from([("first", vec![Some(user("Alice")), None])]),
        child: Some(Box::new(Tree { marker: SECRET, accounts: BTreeMap::new(), child: None })),
    };
    assert_eq!(format!("{tree:?}"), format!(
        "Tree(marker = <sensitive>, accounts = {{first=[{ALICE}, null]}}, child = Tree(marker = <sensitive>, accounts = {{}}, child = null))"
    ));
    fn has_pii<T: PiiSafeValue>(_: &T) -> bool { T::HAS_PII }
    assert!(has_pii(&tree));
    assert!(has_pii(&Vec::<Option<User>>::new()));
    assert!(!has_pii(&Vec::<Option<u32>>::new()));
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Session {
    #[pii(mask)]
    email: &'static str,
}

impl Session {
    // Unlike state fields, these body-only members are not part of the projection.
    const SECRET_ID: u16 = 1234;
    fn auth_token(&self) -> &'static str { SECRET }
}

#[test]
fn only_declared_fields_contribute_to_the_struct_projection() {
    let session = Session { email: SECRET };
    assert_eq!(session.to_string(), "Session(email = <sensitive>)");
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Envelope {
    #[pii(nested)]
    user: User,
}

#[test]
fn nested_field_alone_can_carry_the_has_pii_contract() {
    assert_eq!(Envelope { user: user("Alice") }.to_string(), format!("Envelope(user = {ALICE})"));
    // Ordinary Rust container Debug still reaches the derived redacting Debug.
    assert_eq!(format!("{:?}", vec![user("Alice")]), format!("[{ALICE}]"));
}

struct Poison(Cell<usize>);

impl PiiSafeValue for Poison {
    const HAS_PII: bool = true;

    fn fmt_pii(&self, _: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        self.0.set(self.0.get() + 1);
        panic!("redacted field formatter was invoked");
    }
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Redacted {
    #[pii(mask)]
    mask: Poison,
    #[pii(hide)]
    hide: Poison,
}

#[test]
fn all_formatting_entry_points_bypass_masked_and_hidden_formatters() {
    let value = Redacted { mask: Poison(Cell::new(0)), hide: Poison(Cell::new(0)) };
    let expected = "Redacted(mask = <sensitive>, +1 hidden properties)";
    assert_eq!(format!("{value:?}"), expected);
    assert_eq!(format!("{value:#?}"), expected);
    assert_eq!(format!("{value}"), expected);
    assert_eq!(format!("{}", Safe(&value)), expected);
    assert_eq!(value.mask.0.get(), 0);
    assert_eq!(value.hide.0.get(), 0);
}

struct FailsAfterPrefix;

impl PiiSafeValue for FailsAfterPrefix {
    const HAS_PII: bool = false;

    fn fmt_pii(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("partial")?;
        Err(std::fmt::Error)
    }
}

#[derive(PiiSafe)]
#[pii(has_pii)]
struct Fallible {
    #[pii(mask)]
    marker: Poison,
    failing: FailsAfterPrefix,
    later: &'static str,
}

#[test]
fn mid_render_error_propagates_without_rendering_later_fields() {
    use std::fmt::Write as _;

    let value = Fallible {
        marker: Poison(Cell::new(0)), failing: FailsAfterPrefix, later: "not reached",
    };
    let mut output = String::new();
    assert!(write!(&mut output, "{value}").is_err());
    assert_eq!(output, "Fallible(marker = <sensitive>, failing = partial");
    output.clear();
    assert!(write!(&mut output, "{value:#?}").is_err());
    assert_eq!(output, "Fallible(marker = <sensitive>, failing = partial");
    assert_eq!(value.marker.0.get(), 0);
}
