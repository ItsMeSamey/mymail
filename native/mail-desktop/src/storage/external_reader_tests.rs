use super::*;
use crate::{store::Store, tests::Fixture};

#[test]
fn selected_external_mime_body_contributes_its_bytes_to_the_profile() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"UPDATE message_parts SET data_location=2, data=NULL WHERE id=20");
    let profile = fixture.path();
    let store = Store::open(&profile).unwrap();
    assert!(store.read_body(1, 10, Ok).is_err());
    let snapshot = || measure_view(Some(&profile), None);
    let before = snapshot();
    let Amount::Measured(sqlite_bytes) = sum_usage(&before.profile_usage) else {
        panic!("missing SQLite profile bytes");
    };
    assert_eq!(before.profile_usage.external, Amount::Empty);
    let dir = profile.with_file_name("mail.db_att");
    std::fs::create_dir(&dir).unwrap();
    let payload = b"Synthetic external message text. ".repeat(512);
    std::fs::write(dir.join("20"), &payload).unwrap();
    let read = store.read_body(1, 10, |p| Ok(p.bytes)).unwrap();
    assert_eq!(read, payload);
    let external = read.len() as u64;
    let after = snapshot();
    assert_eq!(after.profile_usage.external, Amount::Measured(external));
    let total = sqlite_bytes + external;
    assert_eq!(sum_usage(&after.profile_usage), Amount::Measured(total));
    let ui = Presentation::new(Some(&after), true, &[]);
    assert_ne!(ui.summary, Presentation::new(Some(&before), true, &[]).summary);
    assert_eq!(ui.summary, profile_total(&[], &bytes(total, &[])));
    assert_eq!(ui.files[4].value,
        amount_and_share(&[], &bytes(external, &[]), &format_share(&[], external, total)));
    assert_eq!(ui.chart.arcs().iter().map(|a| a.segment.weight).sum::<u64>(), total);
}
