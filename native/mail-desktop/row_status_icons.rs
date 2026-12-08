// Build-time adapter for the original Inbox, Home Compose and reader action vectors.
use std::{fmt::Write, fs, path::Path};

pub fn generate(out: &Path) {
    println!("cargo:rerun-if-changed=row_status_icons.rs");
    let source = contours(|asset| {
        let file = format!("../../app/src/main/res/drawable/{asset}.xml");
        println!("cargo:rerun-if-changed={file}");
        fs::read_to_string(&file).unwrap_or_else(|e| panic!("{file}: {e}"))
    });
    fs::write(out.join("row_status_icons.rs"), source).expect("write Mail icon contours");
}

fn contours(mut read: impl FnMut(&str) -> String) -> String {
    let mut source = String::new();
    let mut max_points = 0;
    let mut drawn: Vec<(&str, String)> = Vec::new();
    for (role, file, mirrored, tinted) in [
        ("ANSWERED", "message_list_reply", true, false),
        ("FORWARDED", "message_list_forward", true, false),
        ("BOTH", "message_list_compare_arrows", true, false),
        ("EDIT", "ic_edit", false, true),
        ("REPLY", "ic_reply", true, true),
        ("FORWARD", "ic_forward", true, true),
    ] {
        let xml = read(file);
        let (vector, tail) = xml.trim().strip_prefix("<vector").and_then(|s| s.split_once('>')).expect("expected <vector>");
        let (path, end) = tail.trim_start().strip_prefix("<path").and_then(|s| s.split_once("/>")).expect("expected one <path/>");
        assert_eq!(end.trim(), "</vector>", "{file}: extra contents after path");
        let attrs = |tag: &str, expected: &[(&str, &str)]| {
            let mut rest = tag.trim();
            let mut seen = Vec::new();
            while !rest.is_empty() {
                let (key, value) = rest.split_once('=').expect("expected attribute");
                let (value, next) = value.trim_start().strip_prefix('"').and_then(|s| s.split_once('"')).expect("expected quoted value");
                let key = key.trim();
                assert!(expected.iter().any(|&(k, v)| k == key && (k == "android:pathData" || v == value))
                    && !seen.contains(&key), "{file}: unsupported or duplicate {key}");
                seen.push(key);
                rest = next.trim_start();
            }
            assert_eq!(seen.len(), expected.len(), "{file}: missing attribute");
        };
        let mut attributes = vec![("xmlns:android", "http://schemas.android.com/apk/res/android"),
            ("android:width", "24dp"), ("android:height", "24dp"), ("android:viewportWidth", "960"),
            ("android:viewportHeight", "960")];
        if mirrored { attributes.push(("android:autoMirrored","true")); }
        if tinted { attributes.push(("android:tint","?attr/colorControlNormal")); }
        attrs(vector, &attributes);
        attrs(path, &[("android:fillColor", "@android:color/white"), ("android:pathData", "")]);
        let path = path.split_once("android:pathData").unwrap().1.trim_start().strip_prefix('=').unwrap()
            .trim_start().strip_prefix('"').unwrap().split_once('"').unwrap().0;
        let mut contour = String::new();
        let mut open = false;
        let mut current = [0; 2];
        let mut rest = path.trim();
        let mut points = 0;
        while !rest.is_empty() {
            let command = rest.as_bytes()[0];
            assert!(matches!(command, b'M' | b'L' | b'Q' | b'Z'), "{file}: unsupported path command {command}");
            let tail = &rest[1..];
            let (args, next) = tail.split_at(tail.find(|c: char| c.is_ascii_alphabetic()).unwrap_or(tail.len()));
            let coordinates: Vec<i32> = args.split(|c: char| c == ',' || c.is_ascii_whitespace()).filter(|s| !s.is_empty())
                .map(|s| {
                    let n = s.parse::<f64>().expect("expected drawable coordinate") * 6.0;
                    assert!((0.0..=5760.0).contains(&n) && n.fract() == 0.0, "{file}: unsupported coordinate {s}");
                    n as i32
                }).collect();
            // Exactly represent the Android quadratic as a cubic using integer sixths of a viewport unit.
            let control = |a: i32, b: i32| {
                assert_eq!((a + 2 * b) % 3, 0, "{file}: inexact quadratic control");
                (a + 2 * b) / 3
            };
            match (command, coordinates.as_slice()) {
                (b'M', &[x, y]) if !open => { writeln!(contour, "Segment::Move({x},{y}),").unwrap(); current = [x,y]; open = true; points += 1; }
                (b'L', &[x, y]) if open => { writeln!(contour, "Segment::Line({x},{y}),").unwrap(); current = [x,y]; points += 1; }
                (b'Q', &[a,b,x,y]) if open => {
                    writeln!(contour, "Segment::Cubic({},{},{},{},{x},{y}),", control(current[0],a), control(current[1],b),
                        control(x,a), control(y,b)).unwrap();
                    current = [x,y]; points += 3;
                }
                (b'Z', &[]) if open => { contour.push_str("Segment::Close,\n"); open = false; }
                _ => panic!("{file}: invalid command or coordinates at {rest}"),
            }
            rest = next;
        }
        assert!(points > 0 && !open, "{file}: expected a closed contour");
        max_points = max_points.max(points);
        if let Some((original, _)) = drawn.iter().find(|(_, path)| path == &contour) {
            // Same immutable path storage, not a second array or an inferred artwork role.
            writeln!(source, "pub(crate) use self::{original} as {role};").unwrap();
        } else {
            writeln!(source, "pub(crate) static {role}: &[Segment] = &[\n{contour}];").unwrap();
            drawn.push((role, contour));
        }
    }
    writeln!(source, "#[cfg_attr(not(windows), allow(dead_code))] pub(crate) const MAX_PATH_POINTS: usize = {max_points};").unwrap();
    source
}

#[cfg(test)]
#[test]
fn a_reader_edit_changes_only_its_own_contour_and_the_common_buffer_bound() {
    let render = |changed: bool| contours(|asset| {
        let drawable = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../app/src/main/res/drawable")
            .join(format!("{asset}.xml"));
        let mut xml = fs::read_to_string(drawable).unwrap();
        // Substitute just the path. The original per-role asset and its vector
        // attributes still have to exist and validate on both generator calls.
        let path = match asset {
            "message_list_reply" => "M0,0L1,1Z".to_owned(),
            "ic_reply" if changed => format!("M0,0{}Z", "L5,5".repeat(60)),
            "ic_reply" => "M0 0 L1 1 Z".to_owned(), // equal geometry despite different syntax
            "message_list_forward" | "ic_forward" => "M0,0L2,2Z".to_owned(),
            "message_list_compare_arrows" => "M0,0L3,3Z".to_owned(),
            "ic_edit" => "M0,0L4,4Z".to_owned(),
            _ => unreachable!(),
        };
        let start = xml.find("android:pathData=\"").unwrap() + "android:pathData=\"".len();
        let end = start + xml[start..].find('"').unwrap();
        xml.replace_range(start..end, &path);
        xml
    });
    let shared = render(false);
    assert_eq!(shared.matches(": &[Segment] = &[").count(), 4);
    assert!(shared.contains("use self::ANSWERED as REPLY;"));
    assert!(shared.contains("use self::FORWARDED as FORWARD;"));
    let changed = render(true);
    assert_eq!(changed.matches(": &[Segment] = &[").count(), 5);
    assert!(changed.contains("static REPLY: &[Segment] = &["));
    assert!(changed.contains("static ANSWERED: &[Segment] = &[\nSegment::Move(0,0),\nSegment::Line(6,6),"));
    assert!(changed.contains("use self::FORWARDED as FORWARD;"));
    assert!(changed.contains("MAX_PATH_POINTS: usize = 61;"));
}
