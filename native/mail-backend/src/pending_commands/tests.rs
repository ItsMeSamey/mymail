//! Synthetic regression cases ported from the persisted Android command codec.

use super::*;
use alloc::{format, string::String, vec, vec::Vec};

const ID: i64 = 123;
const NAMED: &str = r#"{"protocol":"imap","host":"host","port":993,"security":"SSL_TLS_REQUIRED","authentication":"PLAIN","username":"username","autoDetectNamespace":true,"folderDelimiter":"/","version":1}"#;
const FIRST: &str = r#"{"V":"imap","W":"host","X":993,"Y":"SSL_TLS_REQUIRED","Z":"PLAIN","a0":"username","c0":true,"e0":"/"}"#;
const RECENT: &str = r#"{"f":"imap","g":"host","h":993,"i":"SSL_TLS_REQUIRED","j":"PLAIN","k":"username","m":true,"o":"/"}"#;

fn units(value: &str) -> Vec<u16> { value.encode_utf16().collect() }

fn empty(scope: &str) -> Record {
    decode(ID, "empty_trash", &format!(
        r#"{{"folderId":42,"folderServerId":"remote-trash","mailboxScope":{scope}}}"#,
    )).unwrap()
}

fn canonical(record: &Record) -> String {
    let encoded = encode(record);
    assert_eq!(encoded.name, record.command.command_name());
    encoded.data
}

#[test]
fn appends_with_arguments_and_ignores_a_json_row_identifier() {
    let record = decode(ID, "append", r#"{"uid":"uid","folderId":42,"databaseId":77,"future":[1]}"#).unwrap();
    assert_eq!(record.database_id, ID);
    assert!(record.command == Command::Append { folder_id: 42, uid: Some(units("uid")) });
    let wire = canonical(&record);
    assert!(wire == r#"{"databaseId":123,"folderId":42,"uid":"uid"}"#);
    assert!(decode(ID, "append", &wire).unwrap() == record);
    assert!(decode(ID, "BAD_COMMAND_NAME", &wire).err() == Some(Error::UnknownCommand));
}

#[test]
fn complex_move_copy_map_and_hold_state_round_trip() {
    let data = format!(
        r#"{{"destFolderId":23,"isCopy":true,"newUidMap":{{"uid_1":"uid_other_1","uid_2":"uid_other_2"}},"srcFolderId":42,"sourceServerId":"INBOX","destinationServerId":"Archive","uidValidity":23,"needsReview":true,"reviewId":"synthetic-review","mailboxScope":{FIRST}}}"#,
    );
    let record = decode(ID, "move_or_copy", &data).unwrap();
    assert_eq!(record.database_id, ID);
    let Command::MoveOrCopy { src_folder_id, dest_folder_id, is_copy, new_uid_map, mutation, .. } = &record.command else {
        panic!("move-or-copy command was not decoded");
    };
    assert_eq!((*src_folder_id, *dest_folder_id, *is_copy), (42, 23, true));
    assert!(new_uid_map.as_ref().is_some_and(|map| map.as_slice() == &[
        (units("uid_1"), Some(units("uid_other_1"))),
        (units("uid_2"), Some(units("uid_other_2"))),
    ]));
    assert_eq!(mutation.uid_validity, Some(23));
    assert!(mutation.review_id == Some(units("synthetic-review")));
    assert!(mutation.needs_review);
    assert!(mutation.mailbox_scope.is_some());
    assert!(decode(ID, "move_or_copy", &canonical(&record)).unwrap() == record);
}

#[test]
fn recognizes_all_three_scope_dialects_and_emits_named_v1() {
    let baseline = empty(NAMED);
    let Command::EmptyTrash { folder_id, folder_server_id, mailbox_scope: Some(Scope::Known(identity)) } = &baseline.command else {
        panic!("empty-trash command was not decoded");
    };
    assert_eq!(*folder_id, 42);
    assert!(folder_server_id.as_ref() == Some(&units("remote-trash")));

    for dialect in [NAMED, FIRST, RECENT] {
        let record = empty(dialect);
        assert!(record == baseline);
        let Command::EmptyTrash { mailbox_scope: Some(scope), .. } = &record.command else {
            panic!("recognized scope was not decoded");
        };
        assert!(scope.matches(identity));
        let saved = canonical(&record);
        for required in [r#""version":1"#, r#""folderDelimiter":"/""#, r#""protocol":"imap""#] {
            assert!(saved.contains(required));
        }
        assert!(!saved.contains(r#""V":"#));
        assert!(!saved.contains(r#""f":"#));
        assert!(decode(ID, "empty_trash", &saved).unwrap() == baseline);
    }
}

#[test]
fn retains_optional_alias_path_and_changed_server() {
    let changed = FIRST.replace(r#""W":"host""#, r#""W":"different.invalid""#)
        .replace(r#""c0":true"#, r#""b0":"example-alias","c0":false,"d0":"mail""#);
    let record = empty(&changed);
    assert!(record != empty(NAMED));
    let saved = canonical(&record);
    for expected in [r#""host":"different.invalid""#, r#""certificateAlias":"example-alias""#,
        r#""pathPrefix":"mail""#, r#""autoDetectNamespace":false"#] {
        assert!(saved.contains(expected));
    }
    assert!(decode(ID, "empty_trash", &saved).unwrap() == record);

    let explicit_null = NAMED.replace(r#""version":1"#, r#""certificateAlias":null,"pathPrefix":null,"version":1"#);
    assert!(empty(&explicit_null) == empty(NAMED));
    let saved = canonical(&empty(&explicit_null));
    assert!(!saved.contains(r#""certificateAlias":"#) && !saved.contains(r#""pathPrefix":"#));
}

#[test]
fn invalid_scopes_are_unmatched_and_retained_verbatim() {
    let rejected = [
        String::from("{}"), String::from("[1]"), String::from("42"),
        RECENT.replace(r#""g""#, r#""W""#),
        RECENT.replace(r#""h":993"#, r#""h":"993""#),
        RECENT.replace(r#""m":true"#, r#""m":true,"m":true"#),
        RECENT.replace(r#""m":true"#, r#""m":true,"\u006d":true"#),
        RECENT.replace(r#","o":"/""#, ""),
        FIRST.replace(r#""e0":"/""#, r#""e0":null"#),
        NAMED.replace(r#","version":1"#, ""),
        NAMED.replace(r#""version":1"#, r#""version":2"#),
        NAMED.replace(r#""version":1"#, r#""version":1,"future":[1, 2]"#),
        NAMED.replace(r#""port":993"#, r#""port":9.93e2"#),
        String::from(r#"{ "extra" : [ "\uD800", false, { "repeated":1, "repeated":2 } ] }"#),
    ];
    let known = empty(NAMED);
    let Command::EmptyTrash { mailbox_scope: Some(Scope::Known(identity)), .. } = &known.command else {
        panic!("named scope was not decoded");
    };
    for raw in rejected {
        let record = empty(&raw);
        assert!(record != known);
        let Command::EmptyTrash { mailbox_scope: Some(scope @ Scope::Held(_)), .. } = &record.command else {
            panic!("nonconforming scope was not held");
        };
        assert!(!scope.matches(identity));
        assert!(scope.to_json() == raw);
        let encoded = canonical(&record);
        assert!(encoded.contains(&format!(r#""mailboxScope":{raw}"#)));
        assert!(decode(ID, "empty_trash", &encoded).unwrap() == record);
    }
}

#[test]
fn utf16_escapes_preserve_paired_and_isolated_surrogates() {
    let record = decode(ID, "append", r#"{"folderId":42,"uid":"x\uD800\u0058\uDC00\uD83D\uDE03\u2028\u2029"}"#).unwrap();
    assert!(record.command == Command::Append {
        folder_id: 42,
        uid: Some(vec![0x0078, 0xd800, 0x0058, 0xdc00, 0xd83d, 0xde03, 0x2028, 0x2029]),
    });
    let wire = canonical(&record);
    assert!(wire.contains(r#"x\ud800X\udc00😃\u2028\u2029"#));
    assert!(decode(ID, "append", &wire).unwrap() == record);

    let literal = decode(ID, "append", r#"{"folderId":42,"uid":"😃"}"#).unwrap();
    let escaped = decode(ID, "append", r#"{"folderId":42,"uid":"\uD83D\uDE03"}"#).unwrap();
    assert!(literal == escaped);
}

#[test]
fn missing_and_null_optional_fields_do_not_change_the_typed_value() {
    assert!(empty("null") == decode(ID, "empty_trash", r#"{"folderId":42,"folderServerId":"remote-trash"}"#).unwrap());
    assert!(!canonical(&empty("null")).contains("mailboxScope"));
    let append = decode(ID, "append", r#"{"folderId":42,"uid":null}"#).unwrap();
    assert!(append == decode(ID, "append", r#"{"folderId":42}"#).unwrap());
    assert!(!canonical(&append).contains(r#""uid":"#));
    let delete = decode(ID, "delete", r#"{"folderId":42,"uids":["first",null,"last"]}"#).unwrap();
    assert!(canonical(&delete).contains(r#""uids":["first",null,"last"]"#));
}

#[test]
fn duplicate_command_fields_and_map_keys_follow_distinct_rules() {
    let append = decode(ID, "append", r#"{"folderId":23,"folderId":42,"uid":"first","uid":"last"}"#).unwrap();
    assert!(append.command == Command::Append { folder_id: 42, uid: Some(units("last")) });
    assert!(decode(ID, "move_or_copy", r#"{"newUidMap":{"uid":"first","\u0075id":"last"}}"#).err()
        == Some(Error::DuplicateKey));
    let command = decode(ID, "move_or_copy", r#"{"newUidMap":{"uid":null,"\u0075id":"last"}}"#).unwrap();
    assert!(canonical(&command).contains(r#""newUidMap":{"uid":"last"}"#));
}

#[test]
fn all_supported_command_names_keep_their_wire_names_and_data() {
    let cases = [
        ("append", r#"{"folderId":42,"uid":"mail"}"#),
        ("replace", r#"{"folderId":42,"uploadMessageId":9,"deleteMessageId":6,"uploadLocalUid":"staged","uploadMessageIdentity":"new","deleteMessageIdentity":"old"}"#),
        ("mark_all_as_read", r#"{"folderId":42,"localOnly":true}"#),
        ("set_flag", r#"{"folderId":42,"newState":true,"flag":"FLAGGED","uids":["fixture"]}"#),
        ("delete", r#"{"folderId":42,"uids":["fixture"]}"#),
        ("expunge", r#"{"folderId":42,"transferStarted":true,"transferWithoutUidMap":true,"movedUidValidity":99,"movedUids":{"a":"b"},"reportedFolders":[5,null,8]}"#),
        ("move_or_copy", r#"{"srcFolderId":42,"destFolderId":23,"isCopy":false,"uids":["fixture"]}"#),
        ("move_and_mark_as_read", r#"{"srcFolderId":42,"destFolderId":23,"newUidMap":{"before":"after"}}"#),
        ("empty_spam", r#"{"folderId":42,"folderServerId":"server-junk"}"#),
        ("empty_trash", r#"{"folderId":42,"folderServerId":"server-trash"}"#),
    ];
    for (name, input) in cases {
        assert!(supported_name(name));
        assert_eq!(is_empty_folder(name), matches!(name, "empty_spam" | "empty_trash"));
        let record = decode(ID, name, input).unwrap();
        assert_eq!(record.command.command_name(), name);
        let encoded = encode(&record);
        assert_eq!(encoded.name, name);
        assert!(decode(ID, name, &encoded.data).unwrap() == record);
    }
    assert!(!supported_name("unknown_fixture"));
    assert!(decode(ID, "set_flag", r#"{"flag":"UNKNOWN_FLAG"}"#).err() == Some(Error::InvalidFlag));
    assert!(decode(ID, "append", r#"{"uid":"fixture"} []"#).err() == Some(Error::InvalidJson));
}

#[test]
fn typed_duplicate_map_keys_keep_the_first_slot_and_the_last_value() {
    let record = Record {
        database_id: ID,
        command: Command::MoveOrCopy {
            src_folder_id: 42,
            dest_folder_id: 23,
            is_copy: true,
            uids: None,
            new_uid_map: Some(vec![
                (units("z-first"), Some(units("old"))),
                (units("a-second"), Some(units("retained"))),
                (units("x-omit"), Some(units("initially present"))),
                (units("z-first"), Some(units("latest"))),
                (units("x-omit"), None),
            ]),
            mutation: FolderMutation::default(),
        },
    };
    let wire = canonical(&record);
    assert!(wire.contains(r#""newUidMap":{"z-first":"latest","a-second":"retained"}"#));
    let restored = decode(ID, "move_or_copy", &wire).unwrap();
    assert!(canonical(&restored) == wire);
}

#[test]
fn strict_scope_integers_are_distinct_from_general_java_longs() {
    for json_long in ["42.0", "4.2e1", r#""42.0""#] {
        let data = format!(r#"{{"folderId":{json_long},"uid":"fixture"}}"#);
        let decoded = decode(ID, "append", &data).unwrap();
        assert!(decoded.command == Command::Append { folder_id: 42, uid: Some(units("fixture")) });
        assert!(canonical(&decoded) == r#"{"databaseId":123,"folderId":42,"uid":"fixture"}"#);
    }
    for encoded_port in ["993.0", "9.93e2", r#""993""#] {
        let raw = NAMED.replace("993", encoded_port);
        let held = empty(&raw);
        let Command::EmptyTrash { mailbox_scope: Some(Scope::Held(scope)), .. } = &held.command else {
            panic!("non-integer scope port was not held for review");
        };
        assert!(scope.as_json() == raw);
    }
}

#[test]
fn malformed_earlier_duplicate_is_not_rescued_by_a_valid_last_field() {
    assert!(decode(ID, "append", r#"{"folderId":"bad","folderId":42,"uid":"fixture"}"#)
        .err() == Some(Error::InvalidField));
    assert!(decode(ID, "append", r#"{"uid":{},"uid":"fixture","folderId":42}"#)
        .err() == Some(Error::InvalidField));
    assert!(decode(ID, "set_flag", r#"{"flag":"UNKNOWN_FLAG","flag":"SEEN"}"#)
        .err() == Some(Error::InvalidFlag));
}

#[test]
fn exact_set_flag_delete_and_replace_wire_keys() {
    let mailbox_scope = Scope::Known(MailboxScope {
        protocol: units("imap"),
        host: units("host"),
        port: 993,
        security: units("SSL_TLS_REQUIRED"),
        authentication: units("PLAIN"),
        username: units("username"),
        certificate_alias: Some(units("fixture-alias")),
        auto_detect_namespace: false,
        path_prefix: Some(units("prefix")),
        folder_delimiter: units("/"),
    });
    let mutation = FolderMutation {
        mailbox_scope: Some(mailbox_scope),
        source_server_id: Some(units("INBOX")),
        destination_server_id: Some(units("Archive")),
        uid_validity: Some(23),
        needs_review: true,
        review_id: Some(units("held-fixture")),
        reported_folders: Some(vec![Some(42), None, Some(23)]),
        transfer_started: true,
        transfer_without_uid_map: true,
        moved_uid_validity: Some(29),
        moved_uids: Some(vec![(units("old"), Some(units("new")))]),
    };
    let set_flag = Record {
        database_id: ID,
        command: Command::SetFlag {
            folder_id: 42, new_state: true, flag: Some(Flag::Seen),
            uids: Some(vec![Some(units("uid")), None]), mutation: mutation.clone(),
        },
    };
    let delete = Record {
        database_id: ID,
        command: Command::Delete {
            folder_id: 42, uids: Some(vec![Some(units("uid")), None]), mutation,
        },
    };
    let replace = Record {
        database_id: ID,
        command: Command::Replace {
            folder_id: 42, upload_message_id: 19, delete_message_id: 17,
            upload_local_uid: Some(units("staged")), upload_message_identity: Some(units("current")),
            delete_message_identity: Some(units("previous")),
        },
    };
    let expected_flag = concat!(
        r#"{"databaseId":123,"destinationServerId":"Archive","flag":"SEEN","folderId":42,"mailboxScope":{"authentication":"PLAIN","autoDetectNamespace":false,"certificateAlias":"fixture-alias","folderDelimiter":"/","host":"host","pathPrefix":"prefix","port":993,"protocol":"imap","security":"SSL_TLS_REQUIRED","username":"username","version":1},"#,
        r#""movedUidValidity":29,"movedUids":{"old":"new"},"needsReview":true,"newState":true,"reportedFolders":[42,null,23],"reviewId":"held-fixture","sourceServerId":"INBOX","transferStarted":true,"transferWithoutUidMap":true,"uidValidity":23,"uids":["uid",null]}"#,
    );
    let expected_delete = concat!(
        r#"{"databaseId":123,"destinationServerId":"Archive","folderId":42,"mailboxScope":{"authentication":"PLAIN","autoDetectNamespace":false,"certificateAlias":"fixture-alias","folderDelimiter":"/","host":"host","pathPrefix":"prefix","port":993,"protocol":"imap","security":"SSL_TLS_REQUIRED","username":"username","version":1},"#,
        r#""movedUidValidity":29,"movedUids":{"old":"new"},"needsReview":true,"reportedFolders":[42,null,23],"reviewId":"held-fixture","sourceServerId":"INBOX","transferStarted":true,"transferWithoutUidMap":true,"uidValidity":23,"uids":["uid",null]}"#,
    );
    let expected_replace = r#"{"databaseId":123,"deleteMessageId":17,"deleteMessageIdentity":"previous","folderId":42,"uploadLocalUid":"staged","uploadMessageId":19,"uploadMessageIdentity":"current"}"#;
    for (record, wire) in [(set_flag, expected_flag), (delete, expected_delete), (replace, expected_replace)] {
        assert!(canonical(&record) == wire);
        assert!(decode(ID, record.command.command_name(), wire).unwrap() == record);
    }
}
