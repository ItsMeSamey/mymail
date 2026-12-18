//! Compatible mailbox proof for destructive pending actions.
use alloc::string::{String, ToString};
use alloc::vec::Vec;

use super::json::{write_string, Node, Value};

/// Canonical version 1 mailbox identity. Strings contain Java UTF-16 code
/// units, which must be compared without replacement or normalization.
#[derive(Clone, PartialEq, Eq)]
pub struct MailboxScope {
    pub protocol: Vec<u16>,
    pub host: Vec<u16>,
    pub port: i32,
    pub security: Vec<u16>,
    pub authentication: Vec<u16>,
    pub username: Vec<u16>,
    pub certificate_alias: Option<Vec<u16>>,
    pub auto_detect_namespace: bool,
    pub path_prefix: Option<Vec<u16>>,
    pub folder_delimiter: Vec<u16>,
}

/// Opaque source value from storage whose mailbox identity cannot be
/// established. Historical Moshi readers framed these without validating
/// every interior token. Only the decoder can create a held value.
#[derive(Clone, PartialEq, Eq)]
pub struct HeldScope(String);

impl HeldScope {
    pub fn as_json(&self) -> &str {
        &self.0
    }
}

#[derive(Clone, PartialEq, Eq)]
pub enum Scope {
    Known(MailboxScope),
    Held(HeldScope),
}

impl Scope {
    /// Reconstitute a held JVM value only if it is still one complete,
    /// unrecognized scope. Never upgrade a held record to known on rewrite.
    pub fn restore_held(raw: &str) -> Option<Self> {
        let node = super::json::parse_scope(raw).ok()?;
        match decode(node) {
            Some(held @ Self::Held(_)) => Some(held),
            _ => None,
        }
    }

    /// Compare only complete, recognized v1 identities.
    pub fn matches(&self, current: &MailboxScope) -> bool {
        matches!(self, Self::Known(scope) if scope == current)
    }

    /// Canonical v1 JSON for known identities; exact original JSON for held ones.
    /// Treat this result as storage data, not diagnostic text.
    pub fn to_json(&self) -> String {
        let mut output = String::new();
        encode(&mut output, self);
        output
    }
}

const PROTOCOL: usize = 0;
const HOST: usize = 1;
const PORT: usize = 2;
const SECURITY: usize = 3;
const AUTHENTICATION: usize = 4;
const USERNAME: usize = 5;
const CERTIFICATE_ALIAS: usize = 6;
const AUTO_DETECT_NAMESPACE: usize = 7;
const PATH_PREFIX: usize = 8;
const FOLDER_DELIMITER: usize = 9;
const VERSION: usize = 10;

const CANONICAL: &[&str] = &[
    "protocol", "host", "port", "security", "authentication", "username",
    "certificateAlias", "autoDetectNamespace", "pathPrefix", "folderDelimiter",
    "version",
];
const FIRST_RETAIL: &[&str] = &["V", "W", "X", "Y", "Z", "a0", "b0", "c0", "d0", "e0"];
const RECENT_RETAIL: &[&str] = &["f", "g", "h", "i", "j", "k", "l", "m", "n", "o"];
const DIALECTS: [&[&str]; 3] = [CANONICAL, FIRST_RETAIL, RECENT_RETAIL];

fn field(dialect: &[&str], name: &[u16]) -> Option<usize> {
    dialect.iter().position(|key| key.encode_utf16().eq(name.iter().copied()))
}

/// The small, shallow prefix that Moshi's scope reader actually inspects.
pub(super) struct ScopeFields {
    dialect: Option<usize>,
    seen: u16,
}

#[derive(Clone, Copy)]
pub(super) enum FieldKind {
    Text,
    OptionalText,
    Integer,
    Boolean,
}

impl ScopeFields {
    pub(super) fn new() -> Self {
        Self { dialect: None, seen: 0 }
    }

    fn index(&mut self, name: &[u16]) -> Option<usize> {
        let dialect = match self.dialect {
            Some(dialect) => dialect,
            None => {
                let dialect = DIALECTS.iter().position(|names| field(names, name).is_some())?;
                self.dialect = Some(dialect);
                dialect
            }
        };
        let index = field(DIALECTS[dialect], name)?;
        let bit = 1 << index;
        if self.seen & bit != 0 {
            return None;
        }
        self.seen |= bit;
        Some(index)
    }

    /// Unknown, mixed and duplicate names stop the legacy adapter before it
    /// even peeks the field's value.
    pub(super) fn key(&mut self, name: &[u16]) -> Option<FieldKind> {
        Some(match self.index(name)? {
            PORT | VERSION => FieldKind::Integer,
            AUTO_DETECT_NAMESPACE => FieldKind::Boolean,
            CERTIFICATE_ALIAS | PATH_PREFIX => FieldKind::OptionalText,
            _ => FieldKind::Text,
        })
    }
}

fn required_text(value: Option<Value<'_>>) -> Option<Vec<u16>> {
    match value {
        Some(Value::String(value)) => Some(value),
        _ => None,
    }
}

fn optional_text(value: Option<Value<'_>>) -> Option<Option<Vec<u16>>> {
    match value {
        Some(Value::String(value)) => Some(Some(value)),
        Some(Value::Null) | None => Some(None),
        _ => None,
    }
}

fn integer(value: Option<Value<'_>>) -> Option<i32> {
    match value {
        // The reader already validated JSON number syntax. Parsing as i32
        // rejects decimals, exponents and numbers outside Java int range.
        Some(Value::Number(value)) => value.parse().ok(),
        _ => None,
    }
}

fn read_known(entries: Vec<(Vec<u16>, Node<'_>)>) -> Option<MailboxScope> {
    let mut names = ScopeFields::new();
    let mut fields: [Option<Value<'_>>; CANONICAL.len()] = core::array::from_fn(|_| None);
    for (name, node) in entries {
        fields[names.index(&name)?] = Some(node.value);
    }

    // Only optimized historical writers omitted the compiler-folded version.
    if names.dialect? == 0 && integer(fields[VERSION].take()) != Some(1) {
        return None;
    }
    let Some(Value::Bool(auto_detect_namespace)) = fields[AUTO_DETECT_NAMESPACE].take() else {
        return None;
    };
    Some(MailboxScope {
        protocol: required_text(fields[PROTOCOL].take())?,
        host: required_text(fields[HOST].take())?,
        port: integer(fields[PORT].take())?,
        security: required_text(fields[SECURITY].take())?,
        authentication: required_text(fields[AUTHENTICATION].take())?,
        username: required_text(fields[USERNAME].take())?,
        certificate_alias: optional_text(fields[CERTIFICATE_ALIAS].take())?,
        auto_detect_namespace,
        path_prefix: optional_text(fields[PATH_PREFIX].take())?,
        folder_delimiter: required_text(fields[FOLDER_DELIMITER].take())?,
    })
}

pub(super) fn decode(node: Node<'_>) -> Option<Scope> {
    let Node { raw, value } = node;
    let known = match value {
        Value::Null => return None,
        Value::Object(entries) => read_known(entries),
        _ => None,
    };
    Some(match known {
        Some(scope) => Scope::Known(scope),
        None => Scope::Held(HeldScope(raw.to_string())),
    })
}

fn write_text(output: &mut String, key: &str, value: &[u16]) {
    output.push('"');
    output.push_str(key);
    output.push_str("\":");
    write_string(output, value);
    output.push(',');
}

pub(super) fn encode(output: &mut String, scope: &Scope) {
    let scope = match scope {
        Scope::Known(scope) => scope,
        Scope::Held(original) => {
            output.push_str(original.as_json());
            return;
        }
    };

    // Moshi's reflective ClassJsonAdapter writes fields in name order and
    // omits null values in the default serialization configuration.
    output.push('{');
    write_text(output, "authentication", &scope.authentication);
    output.push_str(if scope.auto_detect_namespace {
        "\"autoDetectNamespace\":true,"
    } else {
        "\"autoDetectNamespace\":false,"
    });
    if let Some(alias) = &scope.certificate_alias {
        write_text(output, "certificateAlias", alias);
    }
    write_text(output, "folderDelimiter", &scope.folder_delimiter);
    write_text(output, "host", &scope.host);
    if let Some(prefix) = &scope.path_prefix {
        write_text(output, "pathPrefix", prefix);
    }
    output.push_str("\"port\":");
    output.push_str(&scope.port.to_string());
    output.push(',');
    write_text(output, "protocol", &scope.protocol);
    write_text(output, "security", &scope.security);
    write_text(output, "username", &scope.username);
    output.push_str("\"version\":1}");
}
