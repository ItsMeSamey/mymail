// Negative-only release preflight: rustc --edition=2021 scripts/mail-source-origin.rs
// mail-source-origin REPO FULL_COMMIT [MANAGED_INPUT_WITNESS]
// Witness: "mail-managed-inputs-v1<TAB>FULL_COMMIT", then one or more
// "java|kotlin<TAB>path" lines from actual compiler inputs; not an attestation.
// A clean filename scan cannot exclude renamed/embedded source, generated
// classes, fetched dependencies, or a different packaged tree.
// No archive, bytecode, or native-library ownership analysis is performed.
// Exit 1: managed-source path or reported managed input. Exit 2: inconclusive/error.
use std::{env, fs, process::{self, Command}};

fn git(repo: &std::ffi::OsStr, args: &[&str]) -> Result<Vec<u8>, String> {
    let mut cmd = Command::new("git");
    for (key, _) in env::vars_os() {
        if key.to_string_lossy().starts_with("GIT_") { cmd.env_remove(key); }
    }
    let out = cmd.env("GIT_NO_LAZY_FETCH", "1").env("GIT_ALLOW_PROTOCOL", "")
        .args(["--no-replace-objects", "-C"]).arg(repo).args(args)
        .output().map_err(|e| e.to_string())?;
    if !out.status.success() { return Err(format!("git: {}", String::from_utf8_lossy(&out.stderr))); }
    Ok(out.stdout)
}

fn scan() -> Result<usize, String> {
    let a: Vec<_> = env::args_os().skip(1).collect();
    if !(2..=3).contains(&a.len()) { return Err("usage: mail-source-origin REPO FULL_COMMIT [MANAGED_INPUT_WITNESS]".into()); }
    let id = a[1].to_str().ok_or("non-ASCII commit")?;
    if !matches!(id.len(), 40 | 64) || !id.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
        || git(&a[0], &["rev-parse", "--verify", &format!("{id}^{{commit}}")])? != format!("{id}\n").as_bytes() {
        return Err("expected full commit object ID".into());
    }
    let tree = git(&a[0], &["ls-tree", "--full-tree", "-rz", id])?;
    let mut count = 0;
    for row in tree.split(|b| *b == 0).filter(|r| !r.is_empty()) {
        let tab = row.iter().position(|b| *b == b'\t').ok_or("malformed tree")?;
        let path = &row[tab + 1..];
        if !row.starts_with(b"100644 blob ") && !row.starts_with(b"100755 blob ") {
            eprintln!("requires independent origin review: {:?}", String::from_utf8_lossy(path));
        }
        if [b".kt".as_slice(), b".kts", b".java"].iter().any(|s|
            path[path.len().saturating_sub(s.len())..].eq_ignore_ascii_case(s)) {
            count += 1;
            if count <= 8 { eprintln!("tracked: {:?}", String::from_utf8_lossy(path)); }
        }
    }
    eprintln!("commit {id}: {count} tracked managed-source paths");
    if let Some(w) = a.get(2) {
        match witness(w, id) {
            Ok(n) => count += n,
            Err(e) if count > 0 => eprintln!("invalid witness: {e}; tracked blocker remains"),
            Err(e) => return Err(e),
        }
    }
    Ok(count)
}

fn witness(w: &std::ffi::OsStr, id: &str) -> Result<usize, String> {
    let data = fs::read_to_string(w).map_err(|e| e.to_string())?;
    let mut rows = data.lines();
    let header = format!("mail-managed-inputs-v1\t{id}");
    if rows.next() != Some(header.as_str()) { return Err("wrong witness version or commit".into()); }
    let mut observed = 0;
    for row in rows {
        let (kind, path) = row.split_once('\t').ok_or("malformed witness row")?;
        if !matches!(kind, "kotlin" | "java") || path.is_empty() || path.chars().any(char::is_control) {
            return Err("invalid managed-input witness".into());
        }
        observed += 1;
        if observed <= 8 { eprintln!("witness reports {kind} input: {path:?}"); }
    }
    if observed == 0 { return Err("empty witness is not origin evidence".into()); }
    eprintln!("{observed} reported managed compiler inputs");
    Ok(observed)
}

fn main() {
    process::exit(match scan() {
        Ok(0) => { eprintln!("INCONCLUSIVE: no managed path observed; release origin not proven"); 2 }
        Ok(_) => 1,
        Err(e) => { eprintln!("INCONCLUSIVE: {e}"); 2 }
    });
}
