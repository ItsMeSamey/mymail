fn main() -> std::io::Result<()> {
    let mut args = std::env::args_os().skip(1).peekable();
    if args.peek().is_some() {
        return mail_desktop::maintain(args).map_err(std::io::Error::other);
    }
    mail_desktop::qt::serve()
}
