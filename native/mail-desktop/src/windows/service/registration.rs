//! The startup command is REG_SZ. Keep filesystem paths in UTF-16.
pub(super) fn command(executable: &[u16], profile: &[u16]) -> Result<Vec<u16>, String> {
    fn quoted(out: &mut Vec<u16>, path: &[u16]) -> Result<(), String> {
        if path.is_empty() || path.contains(&0) || path.contains(&(b'"' as u16)) {
            return Err("Invalid path for the Windows background service.".into());
        }
        out.push(b'"' as u16);
        out.extend_from_slice(path);
        // Backslashes immediately before the closing quote must be doubled.
        out.extend(path.iter().rev().take_while(|&&c| c == b'\\' as u16));
        out.push(b'"' as u16);
        Ok(())
    }
    let mut out = Vec::new();
    quoted(&mut out, executable)?;
    out.extend(" --background --profile ".encode_utf16());
    quoted(&mut out, profile)?;
    if out.len() > 260 {
        return Err("Windows cannot register this background command because its paths are too long.".into());
    }
    out.push(0);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn wide(s: &str) -> Vec<u16> { s.encode_utf16().collect() }
    #[test]
    fn quotes_paths_and_preserves_a_final_backslash() {
        let encoded = command(&wide(r"C:\Mail App\email.exe"), &wide(r"D:\My Mail\")).unwrap();
        assert_eq!(encoded, wide("\"C:\\Mail App\\email.exe\" --background --profile \"D:\\My Mail\\\\\"\0"));
    }
    #[test]
    fn supports_filesystem_surrogates_and_checks_invalid_and_long_paths() {
        let profile = [b'x' as u16, 0xd800];
        assert!(command(&wide("app"), &profile).unwrap().windows(2).any(|pair| pair == profile));
        for path in [wide("a\0b"), wide("a\"b"), wide(&"a".repeat(261))] {
            assert!(command(&wide("app"), &path).is_err());
        }
        let overhead = command(&wide("a"), &wide("p")).unwrap().len() - 2;
        assert!(command(&wide("a"), &wide(&"p".repeat(260-overhead))).is_ok());
        assert!(command(&wide("a"), &wide(&"p".repeat(261-overhead))).is_err());
    }
}
