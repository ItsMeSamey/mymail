//! Host-side producer for the pinned Mail Android native runtime.
mod build;
mod generate;
mod fingerprint;
mod packaged;
mod source;

use std::path::PathBuf;
pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;

pub fn runtime_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("producer lives in android-runtime")
        .to_path_buf()
}

fn run() -> Result<()> {
    let mut args = std::env::args().skip(1);
    let command = args.next().ok_or("expected generate, build or fingerprint subcommand")?;
    let args: Vec<String> = args.collect();
    match command.as_str() {
        "generate" => generate::run(&args),
        "build" => build::run(&args),
        "fingerprint" => fingerprint::run(&args),
        _ => Err(format!("unknown producer subcommand: {command}").into()),
    }
}

fn main() {
    if let Err(error) = run() {
        eprintln!("mail-native-producer: {error}");
        std::process::exit(1);
    }
}
