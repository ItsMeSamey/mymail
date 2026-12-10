//! The constructor-free Java/Moshi pending-command row schema.
use alloc::{collections::{BTreeMap, btree_map::Entry}, string::String, vec::Vec};
use super::{json::{self, Node, Value}, scope,
    types::{Command, Error, Flag, FolderMutation, JavaString, Record, UidMap}};

pub fn decode(database_id: i64, name: &str, data: &str) -> Result<Record, Error> {
    use Command::*;
    let mutation = FolderMutation::default;
    let mut command = match name {
        "append" => Append { folder_id: 0, uid: None },
        "replace" => Replace {
            folder_id: 0, upload_message_id: 0, delete_message_id: 0,
            upload_local_uid: None, upload_message_identity: None, delete_message_identity: None,
        },
        "mark_all_as_read" => MarkAllAsRead { folder_id: 0, local_only: false, mutation: mutation() },
        "set_flag" => SetFlag { folder_id: 0, new_state: false, flag: None, uids: None, mutation: mutation() },
        "delete" => Delete { folder_id: 0, uids: None, mutation: mutation() },
        "expunge" => Expunge { folder_id: 0, mutation: mutation() },
        "move_or_copy" => MoveOrCopy {
            src_folder_id: 0, dest_folder_id: 0, is_copy: false, uids: None, new_uid_map: None, mutation: mutation(),
        },
        "move_and_mark_as_read" => MoveAndMarkAsRead {
            src_folder_id: 0, dest_folder_id: 0, new_uid_map: None, mutation: mutation(),
        },
        "empty_spam" => EmptySpam { folder_id: 0, folder_server_id: None, mailbox_scope: None },
        "empty_trash" => EmptyTrash { folder_id: 0, folder_server_id: None, mailbox_scope: None },
        _ => return Err(Error::UnknownCommand),
    };
    let admits_scope = !matches!(&command, Append { .. } | Replace { .. });
    let input = json::parse_command(data, admits_scope).map_err(|error| match error {
        json::Error::Depth => Error::LimitExceeded,
        json::Error::Syntax | json::Error::Trailing => Error::InvalidJson,
    })?;
    let Value::Object(fields) = input.value else { return Err(Error::InvalidField); };
    let mut field_buf = [0_u8; 32];
    for (field, node) in fields {
        // Last valid occurrence wins; a later field cannot rescue a type error.
        let Some(key) = ascii_field(&field, &mut field_buf) else { continue; };
        match (&mut command, key) {
            (_, "databaseId") => { long(&node.value)?; } // The out-of-band row ID overrides it.
            (Append { folder_id, .. } | Replace { folder_id, .. } | MarkAllAsRead { folder_id, .. }
                | SetFlag { folder_id, .. } | Delete { folder_id, .. } | Expunge { folder_id, .. }
                | EmptySpam { folder_id, .. } | EmptyTrash { folder_id, .. }, "folderId") =>
                *folder_id = long(&node.value)?,
            (Append { uid, .. }, "uid") => *uid = string(node.value)?,
            (Replace { upload_message_id, .. }, "uploadMessageId") => *upload_message_id = long(&node.value)?,
            (Replace { delete_message_id, .. }, "deleteMessageId") => *delete_message_id = long(&node.value)?,
            (Replace { upload_local_uid, .. }, "uploadLocalUid") => *upload_local_uid = string(node.value)?,
            (Replace { upload_message_identity, .. }, "uploadMessageIdentity") => *upload_message_identity = string(node.value)?,
            (Replace { delete_message_identity, .. }, "deleteMessageIdentity") => *delete_message_identity = string(node.value)?,
            (MarkAllAsRead { local_only, .. }, "localOnly") => *local_only = boolean(node.value)?,
            (SetFlag { new_state, .. }, "newState") => *new_state = boolean(node.value)?,
            (SetFlag { flag, .. }, "flag") => *flag = read_flag(node.value)?,
            (SetFlag { uids, .. } | Delete { uids, .. } | MoveOrCopy { uids, .. }, "uids") => *uids = list(node.value, string)?,
            (MoveOrCopy { src_folder_id, .. } | MoveAndMarkAsRead { src_folder_id, .. }, "srcFolderId") => *src_folder_id = long(&node.value)?,
            (MoveOrCopy { dest_folder_id, .. } | MoveAndMarkAsRead { dest_folder_id, .. }, "destFolderId") => *dest_folder_id = long(&node.value)?,
            (MoveOrCopy { is_copy, .. }, "isCopy") => *is_copy = boolean(node.value)?,
            (MoveOrCopy { new_uid_map, .. } | MoveAndMarkAsRead { new_uid_map, .. }, "newUidMap") => *new_uid_map = map(node.value)?,
            (EmptySpam { folder_server_id, .. } | EmptyTrash { folder_server_id, .. }, "folderServerId") => *folder_server_id = string(node.value)?,
            (EmptySpam { mailbox_scope, .. } | EmptyTrash { mailbox_scope, .. }, "mailboxScope") => *mailbox_scope = scope::decode(node),
            (MarkAllAsRead { mutation, .. } | SetFlag { mutation, .. } | Delete { mutation, .. }
                | Expunge { mutation, .. } | MoveOrCopy { mutation, .. } | MoveAndMarkAsRead { mutation, .. }, _) =>
                decode_mutation(mutation, key, node)?,
            _ => {}
        }
    }
    Ok(Record { database_id, command })
}

fn ascii_field<'a>(units: &[u16], buffer: &'a mut [u8; 32]) -> Option<&'a str> {
    let bytes = buffer.get_mut(..units.len())?;
    for (out, &unit) in bytes.iter_mut().zip(units) {
        if unit > 0x7f { return None; }
        *out = unit as u8;
    }
    core::str::from_utf8(bytes).ok()
}

fn decode_mutation(mutation: &mut FolderMutation, key: &str, node: Node<'_>) -> Result<(), Error> {
    match key {
        "mailboxScope" => mutation.mailbox_scope = scope::decode(node),
        "sourceServerId" => mutation.source_server_id = string(node.value)?,
        "destinationServerId" => mutation.destination_server_id = string(node.value)?,
        "uidValidity" => mutation.uid_validity = optional_long(&node.value)?,
        "needsReview" => mutation.needs_review = boolean(node.value)?,
        "reviewId" => mutation.review_id = string(node.value)?,
        "reportedFolders" => mutation.reported_folders = list(node.value, |v| optional_long(&v))?,
        "transferStarted" => mutation.transfer_started = boolean(node.value)?,
        "transferWithoutUidMap" => mutation.transfer_without_uid_map = boolean(node.value)?,
        "movedUidValidity" => mutation.moved_uid_validity = optional_long(&node.value)?,
        "movedUids" => mutation.moved_uids = map(node.value)?,
        _ => {}
    }
    Ok(())
}

fn boolean(value: Value<'_>) -> Result<bool, Error> {
    match value { Value::Bool(value) => Ok(value), _ => Err(Error::InvalidField) }
}

fn string(value: Value<'_>) -> Result<Option<JavaString>, Error> {
    match value {
        Value::Null => Ok(None),
        Value::String(value) => Ok(Some(value)),
        // nextString() accepts a numeric token without rounding.
        Value::Number(value) => Ok(Some(value.bytes().map(u16::from).collect())),
        _ => Err(Error::InvalidField),
    }
}

fn read_flag(value: Value<'_>) -> Result<Option<Flag>, Error> {
    match value {
        Value::Null => Ok(None),
        Value::String(name) => {
            let name = String::from_utf16(&name).map_err(|_| Error::InvalidFlag)?;
            Flag::from_name(&name).map(Some).ok_or(Error::InvalidFlag)
        }
        _ => Err(Error::InvalidFlag),
    }
}

fn list<'a, T>(value: Value<'a>, mut element: impl FnMut(Value<'a>) -> Result<Option<T>, Error>)
    -> Result<Option<Vec<Option<T>>>, Error>
{
    match value {
        Value::Null => Ok(None),
        Value::Array(values) => values.into_iter().map(|node| element(node.value)).collect::<Result<_, _>>().map(Some),
        _ => Err(Error::InvalidField),
    }
}

fn map(value: Value<'_>) -> Result<Option<UidMap>, Error> {
    let entries = match value {
        Value::Null => return Ok(None),
        Value::Object(entries) => entries,
        _ => return Err(Error::InvalidField),
    };
    let mut indexed = BTreeMap::<JavaString, (usize, Option<JavaString>)>::new();
    for (position, (key, node)) in entries.into_iter().enumerate() {
        let value = string(node.value)?;
        match indexed.entry(key) {
            Entry::Vacant(entry) => { entry.insert((position, value)); }
            Entry::Occupied(mut entry) => {
                // Java's old-value check cannot distinguish a present null
                // from a missing key. Keep the original insertion position.
                if entry.get().1.is_some() { return Err(Error::DuplicateKey); }
                entry.get_mut().1 = value;
            }
        }
    }
    let mut ordered = indexed.into_iter().map(|(key, (position, value))| (position, key, value)).collect::<Vec<_>>();
    ordered.sort_unstable_by_key(|(position, _, _)| *position);
    Ok(Some(ordered.into_iter().map(|(_, key, value)| (key, value)).collect()))
}

fn optional_long(value: &Value<'_>) -> Result<Option<i64>, Error> {
    if matches!(value, Value::Null) { Ok(None) } else { long(value).map(Some) }
}

fn long(value: &Value<'_>) -> Result<i64, Error> {
    match value {
        Value::Number(number) => number.parse::<i64>().ok().or_else(|| decimal_long(number.bytes().map(u16::from))),
        Value::String(number) => decimal_long(number.iter().copied()),
        _ => None,
    }.ok_or(Error::InvalidField)
}

fn digit(unit: u16) -> Option<u8> {
    if (0x30..=0x39).contains(&unit) { return Some((unit - 0x30) as u8); }
    // Java Character.digit(char, 10) admits BMP decimal blocks but not
    // supplemental digits written as UTF-16 surrogate pairs.
    const ZERO: [u16; 36] = [
        0x0660, 0x06f0, 0x07c0, 0x0966, 0x09e6, 0x0a66, 0x0ae6, 0x0b66, 0x0be6,
        0x0c66, 0x0ce6, 0x0d66, 0x0de6, 0x0e50, 0x0ed0, 0x0f20, 0x1040, 0x1090,
        0x17e0, 0x1810, 0x1946, 0x19d0, 0x1a80, 0x1a90, 0x1b50, 0x1bb0, 0x1c40,
        0x1c50, 0xa620, 0xa8d0, 0xa900, 0xa9d0, 0xa9f0, 0xaa50, 0xabf0, 0xff10,
    ];
    let preceding = ZERO.partition_point(|zero| *zero <= unit).checked_sub(1)?;
    let offset = unit - ZERO[preceding];
    (offset < 10).then_some(offset as u8)
}

fn sign(input: &mut core::iter::Peekable<impl Iterator<Item = u16>>) -> bool {
    match input.peek().copied() {
        Some(0x2b | 0x2d) => input.next() == Some(0x2d),
        _ => false,
    }
}

/// Match Moshi's BigDecimal.longValueExact fallback without bignums or floats.
/// A long-sized coefficient prefix and trailing zero count suffice.
fn decimal_long(input: impl Iterator<Item = u16>) -> Option<i64> {
    let mut input = input.peekable();
    let negative = sign(&mut input);
    let mut seen_digit = false;
    let mut point = false;
    let mut fraction = 0_i32;
    let mut significant = 0_i64;
    let mut trailing = 0_i64;
    let mut prefix = [0_u8; 19];
    while let Some(unit) = input.peek().copied() {
        if unit == 0x2e && !point {
            point = true;
            input.next();
        } else if let Some(digit) = digit(unit) {
            seen_digit = true;
            input.next();
            if point { fraction = fraction.checked_add(1)?; }
            if digit != 0 || significant != 0 {
                if significant < prefix.len() as i64 { prefix[significant as usize] = digit; }
                significant = significant.checked_add(1)?;
                trailing = if digit == 0 { trailing.checked_add(1)? } else { 0 };
            }
        } else {
            break;
        }
    }
    if !seen_digit { return None; }
    let mut exponent = 0_i64;
    if matches!(input.peek().copied(), Some(0x45 | 0x65)) {
        input.next();
        let negative_exponent = sign(&mut input);
        let mut seen_digit = false;
        for unit in input.by_ref() {
            seen_digit = true;
            exponent = exponent.checked_mul(10)?.checked_add(i64::from(digit(unit)?))?;
            if exponent > i64::from(i32::MAX) + 1 { return None; }
        }
        if !seen_digit { return None; }
        if negative_exponent { exponent = -exponent; }
    }
    if input.next().is_some() { return None; }
    let scale = fraction.checked_sub(i32::try_from(exponent).ok()?)?;
    if significant == 0 { return Some(0); }
    let scale = i64::from(scale);
    if scale > trailing { return None; }
    let total = significant.checked_sub(scale)?;
    if !(1..=prefix.len() as i64).contains(&total) { return None; }
    let mut result = 0_i128;
    for position in 0..total {
        let digit = if position < significant { prefix[position as usize] } else { 0 };
        result = result * 10 + i128::from(digit);
    }
    i64::try_from(if negative { -result } else { result }).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    #[test]
    fn exact_java_longs_do_not_round_or_trim() {
        for (text, expected) in [
            ("9223372036854775807.0", Some(i64::MAX)),
            ("-9223372036854775808.00", Some(i64::MIN)),
            ("9223372036854775808.0", None),
            ("-9223372036854775809", None),
            ("9007199254740993e0", Some(9_007_199_254_740_993)),
            ("+٠٠١٢e+١", Some(120)),
            ("0e2147483647", Some(0)),
            ("0e-2147483648", None),
            ("1.01", None),
            (" 12", None),
        ] {
            assert_eq!(decimal_long(text.encode_utf16()), expected);
        }
        let shifted = alloc::format!("1{}e-39", "0".repeat(40));
        assert_eq!(decimal_long(shifted.encode_utf16()), Some(10));
    }

    #[test]
    fn duplicates_and_nullable_map_fields_use_moshi_order_and_types() {
        let record = decode(42, "move_or_copy",
            r#"{"databaseId":"1e0","srcFolderId":2,"srcFolderId":"3.0","folderId":null,
                "newUidMap":{"z":null,"a":-0,"z":"\uD800"},"uids":[null,1.2e3]}"#,
        ).unwrap();
        assert_eq!(record.database_id, 42);
        let Command::MoveOrCopy { src_folder_id, dest_folder_id, uids, new_uid_map, .. } = record.command else {
            panic!("Wrong command variant");
        };
        assert_eq!(src_folder_id, 3);
        assert_eq!(dest_folder_id, 0);
        assert_eq!(uids, Some(vec![None, Some("1.2e3".encode_utf16().collect())]));
        assert_eq!(new_uid_map, Some(vec![
            (vec![u16::from(b'z')], Some(vec![0xd800])),
            (vec![u16::from(b'a')], Some("-0".encode_utf16().collect())),
        ]));
        assert_eq!(decode(42, "append", r#"{"folderId":null,"folderId":1}"#).err(), Some(Error::InvalidField));
        assert_eq!(decode(42, "append", r#"{"databaseId":null}"#).err(), Some(Error::InvalidField));
        assert_eq!(decode(42, "move_or_copy", r#"{"newUidMap":{"x":"first","x":null}}"#).err(), Some(Error::DuplicateKey));
    }
}
