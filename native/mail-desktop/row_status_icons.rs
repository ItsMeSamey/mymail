// Build-time adapter for Mail's original Inbox status and Home Compose vector paths.
use std::{fmt::Write, fs, path::Path};

pub fn generate(out: &Path) {
    println!("cargo:rerun-if-changed=row_status_icons.rs");
    let mut source = String::new();
    let mut max_points = 0;
    let mirrored = ("android:autoMirrored", "true");
    for (role, asset, appearance) in [
        ("ANSWERED", "message_list_reply", mirrored),
        ("FORWARDED", "message_list_forward", mirrored),
        ("BOTH", "message_list_compare_arrows", mirrored),
        ("EDIT", "ic_edit", ("android:tint", "?attr/colorControlNormal")),
    ] {
        let file = format!("../../app/src/main/res/drawable/{asset}.xml");
        println!("cargo:rerun-if-changed={file}");
        let xml = fs::read_to_string(&file).unwrap_or_else(|e| panic!("{file}: {e}"));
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
        attrs(vector, &[("xmlns:android", "http://schemas.android.com/apk/res/android"),
            ("android:width", "24dp"), ("android:height", "24dp"), ("android:viewportWidth", "960"),
            ("android:viewportHeight", "960"), appearance]);
        attrs(path, &[("android:fillColor", "@android:color/white"), ("android:pathData", "")]);
        let path = path.split_once("android:pathData").unwrap().1.trim_start().strip_prefix('=').unwrap()
            .trim_start().strip_prefix('"').unwrap().split_once('"').unwrap().0;
        writeln!(source, "const {role}: &[Segment] = &[").unwrap();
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
                (b'M', &[x, y]) if !open => { writeln!(source, "Segment::Move({x},{y}),").unwrap(); current = [x,y]; open = true; points += 1; }
                (b'L', &[x, y]) if open => { writeln!(source, "Segment::Line({x},{y}),").unwrap(); current = [x,y]; points += 1; }
                (b'Q', &[a,b,x,y]) if open => {
                    writeln!(source, "Segment::Cubic({},{},{},{},{x},{y}),", control(current[0],a), control(current[1],b),
                        control(x,a), control(y,b)).unwrap();
                    current = [x,y]; points += 3;
                }
                (b'Z', &[]) if open => { source.push_str("Segment::Close,\n"); open = false; }
                _ => panic!("{file}: invalid command or coordinates at {rest}"),
            }
            rest = next;
        }
        assert!(points > 0 && !open, "{file}: expected a closed contour");
        max_points = max_points.max(points);
        source.push_str("];\n");
    }
    writeln!(source, "#[cfg_attr(not(windows), allow(dead_code))] pub(crate) const MAX_PATH_POINTS: usize = {max_points};").unwrap();
    fs::write(out.join("row_status_icons.rs"), source).expect("write Mail icon contours");
}
