use std::env;
use std::path::PathBuf;


#[cfg(target_os = "linux")]
mod linux_quote_icu;

mod stock_labels;

fn main() {
    let out = PathBuf::from(env::var_os("OUT_DIR").expect("Cargo output directory"));
    println!("cargo:rustc-check-cfg=cfg(mail_linux_icu)");
    println!("cargo:rustc-check-cfg=cfg(mail_linux_count_icu)");
    println!("cargo:rustc-check-cfg=cfg(mail_linux_inbox_icu)");
    println!("cargo:rustc-check-cfg=cfg(mail_linux_subject_icu)");
    #[cfg(target_os = "linux")]
    if env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("linux") && env::var_os("HOST") == env::var_os("TARGET") {
        linux_quote_icu::configure(&out);
    }
    stock_labels::generate(&out);
}
