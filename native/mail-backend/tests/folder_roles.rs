use mail_backend::folder_roles::{discover, reconcile, Attributes, Choice, Folder, ListRow, Role, Selected};

#[test]
fn names_are_opaque_and_a_duplicate_can_veto_an_alias() {
    let names: Vec<Vec<u16>> = ["Deleted Items", "Deleted Items", "Junk Email", "Junk E-Mail",
        "Éléments supprimés", "E\u{301}léments supprimés", "[Gmail]/Trash", "Drafts", "INBOX"]
        .iter().map(|s| s.encode_utf16().collect()).collect();
    let flags = [vec![], vec![r"\Flagged"], vec![], vec![], vec![r"\sEnT"],
        vec![], vec![], vec![r"\NoSelect"], vec![]];
    let rows: Vec<_> = names.iter().zip(flags).map(|(name, flags)| {
        let mut attrs = Attributes::default();
        for flag in flags { attrs.add(&flag.encode_utf16().collect::<Vec<_>>()); }
        ListRow { name, attrs }
    }).collect();
    let mut roles = vec![99; rows.len()];
    discover(&"imap-mail.outlook.com".encode_utf16().collect::<Vec<_>>(), false, &rows, &mut roles).unwrap();
    assert_eq!(roles, [0, 0, 0, 0, Role::Sent as i32, 0, 0, -1, -1]);
}

#[test]
fn imported_names_use_exact_utf16_and_policy_releases_stale_ids_in_field_order() {
    let first = [0xd800, 0, 0x65, 0x301];
    let other = [0xfffd, 0, 0xe9];
    let rows = [
        Folder { id: i64::MIN, server_id: &other, role: Role::Sent },
        Folder { id: i64::MAX, server_id: &first, role: Role::Trash },
        Folder { id: 0, server_id: &[], role: Role::Spam },
    ];
    let mut saved = [Choice::default(); 5];
    saved[0] = Choice { id: Some(i64::MIN), manual: true, imported: Some(&first) };
    saved[3] = Choice { id: None, manual: true, imported: None };
    let plan = reconcile(&rows, saved);
    assert_eq!(plan[0], Selected { row: Some(1), manual: true });
    assert_eq!(plan[2], Selected { row: Some(0), manual: false });
    assert_eq!(plan[3], Selected { row: None, manual: true });
    assert_eq!(plan[4], Selected { row: None, manual: false });
}

#[test]
fn edited_manual_import_blocks_both_auto_targets_and_survives_pop() {
    use mail_backend::folder_roles::publication;
    let rows = [
        Folder { id: 1, server_id: &[1], role: Role::Inbox },
        Folder { id: 2, server_id: &[2], role: Role::Trash },
        Folder { id: 3, server_id: &[3], role: Role::Trash },
    ];
    let mut saved = [Choice::default(); 5];
    saved[0] = Choice { id: Some(2), imported: Some(&[3]), manual: true };
    saved[2].imported = Some(&[3]);
    let edited_archive = 2;
    let plan = publication(&rows, saved, edited_archive, false, None);
    assert_eq!(&plan[..6], &[0, -2, -2, -1, -2, -2]);
    assert_eq!(plan[11], 1);
    let pop = publication(&rows, saved, edited_archive, true, Some(1));
    assert_eq!(&pop[..6], &[-2, -2, -2, -3, -2, -2]);
    assert_eq!(pop[11], 0);
    let resolved = publication(&rows, saved, 0, false, Some(1));
    assert_eq!(resolved[1], 2);
    assert_eq!(resolved[5], 1);
    assert_eq!(resolved[11], 2 | 32);
}
