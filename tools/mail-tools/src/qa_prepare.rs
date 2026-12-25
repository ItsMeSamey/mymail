//! Prepare the checked-in instrumentation suite in a separate detached worktree.
use crate::{repo_root, Exit, Result};
use std::ffi::OsStr;
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::{self, Component, Path, PathBuf};
use std::process::{Command, Stdio};

const USAGE: &str = "Usage: mail-tools qa-prepare DESTINATION";

// Resolve existing symlink components as well as destinations which do not yet exist.
// Keeping parent components until after link traversal prevents aliases into the checkout.
fn resolve(path: &Path, traversed: u8) -> io::Result<PathBuf> {
    let mut resolved = PathBuf::new();
    let mut components = path.components();
    while let Some(component) = components.next() {
        match component {
            Component::ParentDir => {
                resolved.pop();
            }
            Component::Normal(name) => {
                resolved.push(name);
                match fs::symlink_metadata(&resolved) {
                    Ok(metadata) if metadata.is_symlink() => {
                        if traversed == 40 {
                            return Err(io::Error::other("Too many destination symlinks"));
                        }
                        let target = fs::read_link(&resolved)?;
                        resolved.pop();
                        resolved.push(target);
                        resolved.push(components.as_path());
                        return resolve(&resolved, traversed + 1);
                    }
                    Ok(_) => {
                        #[cfg(windows)]
                        {
                            // Normalize the filesystem's spelling and volume prefix for
                            // comparison against the canonical product checkout.
                            resolved = fs::canonicalize(&resolved)?;
                        }
                    }
                    Err(error) if error.kind() == io::ErrorKind::NotFound => {}
                    Err(error) => return Err(error),
                }
            }
            _ => resolved.push(component.as_os_str()),
        }
    }
    Ok(resolved)
}

fn git(root: &Path, args: &[&OsStr]) -> Result<Vec<u8>> {
    let output = Command::new("git")
        .arg("-C")
        .arg(root)
        .args(args)
        .stderr(Stdio::inherit())
        .output()?;
    if !output.status.success() {
        return Err(format!("git {args:?} failed ({})", output.status).into());
    }
    Ok(output.stdout)
}

fn copy_new(source: &Path, destination: &Path) -> Result<()> {
    let mut output = OpenOptions::new().write(true).create_new(true).open(destination)?;
    output.write_all(&fs::read(source)?)?;
    Ok(())
}

fn install_recipe(destination: &Path) -> Result<()> {
    let recipe = destination.join("tools/qa");
    let gradle = fs::read(recipe.join("native.gradle.kts"))?;
    // The detached checkout owns the opt-in. Product Gradle stays unchanged.
    let mut build = OpenOptions::new()
        .append(true)
        .create(true)
        .open(destination.join("android/app/build.gradle.kts"))?;
    build.write_all(b"\n")?;
    build.write_all(&gradle)?;

    let acceptance = "PortPresentationAcceptanceTest.kt";
    let tests = destination.join("android/app/src/androidTest/kotlin/app/smallthings/email/android");
    copy_new(&recipe.join(acceptance), &tests.join(acceptance))?;
    // Variant manifests merge above the product and test manifests.
    for (source, source_set) in [
        ("target-manifest.xml", "fossDebug"),
        ("test-manifest.xml", "androidTestFossDebug"),
    ] {
        let source_set = destination.join("android/app/src").join(source_set);
        fs::create_dir_all(&source_set)?;
        copy_new(&recipe.join(source), &source_set.join("AndroidManifest.xml"))?;
    }
    Ok(())
}

pub fn run(args: &[String]) -> Result<()> {
    if matches!(args, [arg] if arg == "-h" || arg == "--help") {
        println!("Prepare the current Mail instrumentation suite for an isolated Android package.\n\n{USAGE}");
        return Ok(());
    }
    let destination = match args {
        [destination] if !destination.starts_with('-') || destination == "-" => destination,
        [end, destination] if end == "--" => destination,
        _ => return Err(Exit { code: 2, message: USAGE.to_owned() }.into()),
    };
    let root = fs::canonicalize(repo_root())?;
    let destination = resolve(&path::absolute(destination)?, 0)?;
    if destination.starts_with(&root) || destination.try_exists()? {
        return Err(Exit {
            code: 2,
            message: "Choose a new directory outside the product checkout.".to_owned(),
        }.into());
    }

    let head = String::from_utf8(git(&root, &["rev-parse".as_ref(), "HEAD".as_ref()])?)?;
    let head = head.trim();
    git(&root, &[
        "worktree".as_ref(), "add".as_ref(), "--detach".as_ref(),
        destination.as_os_str(), head.as_ref(),
    ])?;
    if let Err(error) = install_recipe(&destination) {
        if let Err(cleanup) = git(&root, &[
            "worktree".as_ref(), "remove".as_ref(), "--force".as_ref(), destination.as_os_str(),
        ]) {
            return Err(format!("{error}; failed to remove isolated worktree {}: {cleanup}", destination.display()).into());
        }
        return Err(error);
    }
    println!("Prepared isolated native instrumentation at {} from Mail {head}.", destination.display());
    Ok(())
}
