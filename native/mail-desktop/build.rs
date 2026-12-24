use std::env;
use std::path::PathBuf;
use std::process::Command;

#[cfg(target_os = "linux")]
mod linux_quote_icu;
#[cfg(feature = "legacy-ui")]
mod row_status_icons;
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
    #[cfg(feature = "legacy-ui")]
    row_status_icons::generate(&out);
    stock_labels::generate(&out);
    if !cfg!(feature = "legacy-ui") || env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    println!("cargo:rerun-if-changed=windows-resources/email.rc");
    println!("cargo:rerun-if-changed=src/windows/drafts/dialogs.rc");
    println!("cargo:rerun-if-changed=src/windows/storage/dialogs.rc");
    println!("cargo:rerun-if-changed=src/windows/imap_setup.rc");
    println!("cargo:rerun-if-changed=windows-resources/email.ico");
    println!("cargo:rerun-if-changed=windows-resources/email.manifest");
    let msvc = env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc");
    let (mut compiler, resource) = if msvc {
        println!("cargo:rerun-if-env-changed=RC");
        let mut compiler = Command::new(env::var_os("RC").unwrap_or_else(|| "rc.exe".into()));
        let resource = out.join("email.res");
        compiler.arg("/nologo").arg("/fo").arg(&resource).arg("email.rc");
        // The resource already contains the application manifest with ID 1.
        println!("cargo:rustc-link-arg=/MANIFEST:NO");
        (compiler, resource)
    } else {
        println!("cargo:rerun-if-env-changed=WINDRES");
        let tool = env::var_os("WINDRES").unwrap_or_else(|| {
            if cfg!(windows) {
                return "windres".into();
            }
            let arch = env::var("CARGO_CFG_TARGET_ARCH").expect("Cargo target architecture");
            let prefix = if arch == "x86" { "i686" } else { &arch };
            format!("{prefix}-w64-mingw32-windres").into()
        });
        let mut compiler = Command::new(tool);
        let resource = out.join("email-resource.o");
        compiler.args(["-i", "email.rc", "-O", "coff", "-o"]).arg(&resource);
        (compiler, resource)
    };
    let status = compiler.current_dir("windows-resources").status()
        .expect("Run the Windows SDK resource compiler (RC) or MinGW resource compiler (WINDRES)");
    assert!(status.success(), "Compiling Mail's Windows resources failed: {status}");
    // Native unit tests now link from the library, and open the same dialog
    // resources via GetModuleHandleW(NULL). Link them into all package executables.
    println!("cargo:rustc-link-arg={}", resource.display());
}
