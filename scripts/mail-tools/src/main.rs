//! Maintained Mail repository tooling. Commands retain their original boundaries.
mod apk_size;
mod archive;
mod changelog;
mod ci_util;
mod compression;
mod contributors;
mod debian;
mod demo;
mod delivery;
mod device_util;
mod extract_eml;
mod featureflags_check;
mod imports;
mod locales;
mod merged_pr;
mod notices;
mod oauth;
mod origin_tests;
mod private_text;
mod projection_check;
mod qa_prepare;
mod reader_abi;
mod rename;
mod render_notes;
mod sentinel;
mod visual_apk;

use std::path::PathBuf;
pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;
pub fn repo_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).parent().unwrap().parent().unwrap().to_path_buf()
}
#[derive(Debug)]
pub struct Exit { pub code: i32, pub message: String }
impl std::fmt::Display for Exit {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result { f.write_str(&self.message) }
}
impl std::error::Error for Exit {}
fn run() -> Result<()> {
    let mut args = std::env::args_os().skip(1);
    let command = args.next().ok_or("expected a mail-tools command")?;
    let command = command.to_str().ok_or("command name must be UTF-8")?;
    let args: Vec<std::ffi::OsString> = args.collect();
    match command {
        "extract-eml" => return extract_eml::run_os(&args),
        "screenshot" => return device_util::screenshot_os(&args),
        "debian-build" => return debian::run_os(&args),
        _ => {}
    }
    let args: Vec<String> = args.into_iter().map(|value| value.into_string().map_err(|_| "this command requires UTF-8 arguments"))
        .collect::<std::result::Result<_, _>>()?;
    match command {
        "compress-delivery-apks" => delivery::run(&args),
        "qa-prepare" => qa_prepare::run(&args),
        "locales" => locales::run(&args), "imports" => imports::run(&args),
        "notices" => notices::run(&args), "apk-size" => apk_size::run(&args),
        "verify-compression" => compression::run(&args), "verify-visual-apk" => visual_apk::run(&args),
        "oauth" => oauth::run(&args), "reader-abi" => reader_abi::run(&args),
        "rename" => rename::run(&args), "demo-mailbox" => demo::run(&args),
        "app-cycle" => device_util::cycle(&args),
        "changelog" => changelog::run(&args), "render-notes" => render_notes::run(&args),
        "contributors" => contributors::run(&args), "manage-pr-comment" => ci_util::manage_comment(&args),
        "fluidscan" => ci_util::fluidscan(&args), "validate-actions" => ci_util::validate_actions(&args),
        "validate-labels" => ci_util::validate_labels(&args), "sentinel" => sentinel::run(&args),
        "merged-pr-report" => merged_pr::run(&args), "check-featureflags" => featureflags_check::run(&args),
        "check-source-origin" => origin_tests::run(&args), "check-delivery-projection" => projection_check::run(&args),
        _ => Err(format!("unknown mail-tools command: {command}").into()),
    }
}
fn main() {
    if let Err(error) = run() {
        let code = error.downcast_ref::<Exit>().map_or(1, |exit| exit.code);
        let message = error.to_string();
        if !message.is_empty() { eprintln!("{message}"); }
        std::process::exit(code);
    }
}
