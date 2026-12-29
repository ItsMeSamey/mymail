// The normal executable is a Rust mail worker. The actual Qt presentation
// is loaded only for a desktop launch, never for --core children.
#[cfg(not(target_os = "android"))]
mod desktop_gui;

#[cfg(not(target_os = "android"))]
fn main() {
    let args: Vec<_> = std::env::args_os().collect();
    if args.get(1).is_some_and(|arg| arg == "--core") {
        if args.len() != 2 {
            eprintln!("mymail --core accepts no additional arguments");
            std::process::exit(2);
        }
        std::process::exit(mail_client::stdio_bridge::run_cli());
    }
    match desktop_gui::run(args) {
        Ok(code) => std::process::exit(code),
        Err(error) => {
            eprintln!("Start MyMail GUI: {error}");
            std::process::exit(1);
        }
    }
}

#[cfg(target_os = "android")]
fn main() {
    // Android uses the existing JNI library entry points.
}
