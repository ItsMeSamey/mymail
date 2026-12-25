//! Per-user data directory shared by the desktop app and Linux menu installer.
use std::{env, ffi::OsString, path::PathBuf};

pub(crate) fn locate() -> Result<PathBuf, &'static str> {
    from_env(|name| env::var_os(name))
}

fn from_env(getenv: impl Fn(&str) -> Option<OsString>) -> Result<PathBuf, &'static str> {
    let absolute_dir = |name| getenv(name).map(PathBuf::from).filter(|path| path.is_absolute());
    #[cfg(target_os = "linux")]
    {
        absolute_dir("XDG_DATA_HOME")
            .or_else(|| absolute_dir("HOME").map(|home| home.join(".local/share")))
            .ok_or("Set XDG_DATA_HOME or HOME to an absolute directory.")
    }
    #[cfg(target_os = "windows")]
    {
        absolute_dir("LOCALAPPDATA").ok_or("Set LOCALAPPDATA to a fully qualified directory.")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::Path;

    fn locate(vars: &[(&str, &str)]) -> Result<PathBuf, &'static str> {
        from_env(|name| vars.iter().find(|(key, _)| *key == name)
            .map(|(_, value)| OsString::from(*value)))
    }

    #[test]
    #[cfg(target_os = "linux")]
    fn linux_ignores_invalid_data_directories_and_requires_an_absolute_fallback() {
        let expected_home = Path::new("/home/test/.local/share");
        let expected_xdg = Path::new("/data");
        assert_eq!(locate(&[("XDG_DATA_HOME", "/data"), ("HOME", "/home/test")]).unwrap(), expected_xdg);
        assert_eq!(locate(&[("HOME", "/home/test")]).unwrap(), expected_home);
        assert!(locate(&[]).is_err());
        for invalid in ["", "relative"] {
            assert_eq!(locate(&[("XDG_DATA_HOME", invalid), ("HOME", "/home/test")]).unwrap(), expected_home);
            assert!(locate(&[("XDG_DATA_HOME", invalid)]).is_err());
            assert!(locate(&[("HOME", invalid)]).is_err());
        }
    }

    #[test]
    #[cfg(target_os = "windows")]
    fn windows_requires_a_fully_qualified_app_data_directory() {
        assert!(locate(&[]).is_err());
        for invalid in ["", "relative", r"C:relative", r"\rooted"] {
            assert!(locate(&[("LOCALAPPDATA", invalid)]).is_err());
        }
        for absolute in [r"C:\data", r"\\server\share\data"] {
            assert_eq!(locate(&[("LOCALAPPDATA", absolute)]).unwrap(),
                Path::new(absolute));
        }
    }
}
