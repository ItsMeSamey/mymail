fn main() {
    registrations(std::path::Path::new(&std::env::var_os("OUT_DIR").unwrap()));
}

// Keep the public installed-app registrations in one place. A changed
// Android profile must never silently pair another ID with this callback.
fn registrations(out: &std::path::Path) {
    const PROFILES: &str = include_str!("oauth/ClientIdPreset.kt");
    const PUBLIC: &str = include_str!("oauth/OAuthClientAuthentication.kt");
    let id = |issuer: &str| {
        let profile = PROFILES
            .split_once(&format!("\"{issuer}\" to OAuthIssuerOverride("))
            .unwrap()
            .1
            .split_once(')')
            .unwrap()
            .0;
        assert!(profile.contains("redirectUri = \"http://localhost\""));
        profile
            .split_once("clientId = \"")
            .unwrap()
            .1
            .split_once('"')
            .unwrap()
            .0
    };
    let mobile = include_str!("oauth/release/TbOAuthConfigurationFactory.kt")
        .split_once(r#"issuer = "accounts.google.com""#)
        .unwrap()
        .1
        .split_once("clientId = \"")
        .unwrap()
        .1
        .split_once('"')
        .unwrap()
        .0;
    let google = id("accounts.google.com");
    let microsoft = id("login.microsoftonline.com");
    assert!(PUBLIC.contains(&format!("clientId == \"{google}\"")));
    let public = PUBLIC
        .split_once(") {\n            \"")
        .unwrap()
        .1
        .split_once('"')
        .unwrap()
        .0;
    std::fs::write(out.join("registrations.rs"), format!(
        "const GOOGLE_MOBILE: &str = {mobile:?}; const GOOGLE: &str = {google:?}; const MICROSOFT: &str = {microsoft:?}; const GOOGLE_PUBLIC: &str = {public:?};"
    )).unwrap();
}
