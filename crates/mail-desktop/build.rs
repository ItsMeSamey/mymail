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
    registrations(&out);
    stock_labels::generate(&out);
}

// Keep the public installed-app registrations in one place. A changed
// Android profile must never silently pair another ID with this callback.
fn registrations(out: &std::path::Path) {
    const PROFILES: &str = include_str!("../../android/app/src/main/kotlin/app/smallthings/email/protocols/imap/ClientIdPreset.kt");
    const PUBLIC: &str = include_str!("../../android/app/src/main/kotlin/app/smallthings/email/core/common/oauth/OAuthClientAuthentication.kt");
    let id = |issuer: &str| {
        let profile = PROFILES.split_once(&format!("\"{issuer}\" to OAuthIssuerOverride(")).unwrap().1.split_once(')').unwrap().0;
        assert!(profile.contains("redirectUri = \"http://localhost\""));
        profile.split_once("clientId = \"").unwrap().1.split_once('"').unwrap().0
    };
    let google = id("accounts.google.com");
    let microsoft = id("login.microsoftonline.com");
    assert!(PUBLIC.contains(&format!("clientId == \"{google}\"")));
    let public = PUBLIC.split_once(") {\n            \"").unwrap().1.split_once('"').unwrap().0;
    std::fs::write(out.join("registrations.rs"), format!(
        "const GOOGLE: &str = {google:?}; const MICROSOFT: &str = {microsoft:?}; const GOOGLE_PUBLIC: &str = {public:?};"
    )).unwrap();
}
