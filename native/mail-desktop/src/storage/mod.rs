//! Storage is scoped to the selected desktop profile, not the user's whole disk.
pub(crate) mod accounting;

use accounting::{Amount, Usage};
use std::{io, path::{Path, PathBuf}};
use smallthingz_native_ui::ring::Segment;
use smallthingz_native_ui::mail::{
    storage::{storage_palette, Reading, StorageRing},
    storage_labels::{amount_and_share, format_bytes, format_share, profile_total, StorageLabel as L},
    storage_overview::{Details, Title},
};

/// Draft amounts stay app-wide; None suppresses duplicate reporting of the selected file.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Snapshot {
    profile_usage: Usage,
    shared_drafts: Option<Amount>,
}

impl Snapshot {
    pub(crate) fn failed() -> Self {
        let e = Amount::Error(io::ErrorKind::Other);
        Self { profile_usage: Usage { database: e, wal: e, shm: e, journal: e }, shared_drafts: Some(e) }
    }
}

fn sum_usage(usage: &Usage) -> Amount {
    let mut sum = 0u64;
    let mut unknown = false;
    for part in [usage.database, usage.wal, usage.shm, usage.journal] {
        match part {
            Amount::Error(_) => return part,
            Amount::Unknown => unknown = true,
            Amount::Empty => (),
            Amount::Measured(n) => match sum.checked_add(n) {
                Some(v) => sum = v,
                None => return Amount::Error(io::ErrorKind::InvalidData),
            },
        }
    }
    if unknown { Amount::Unknown } else if sum == 0 { Amount::Empty } else { Amount::Measured(sum) }
}

pub(crate) fn measure_view(profile: Option<&Path>, app_root: Option<&Path>) -> Snapshot {
    measure_with(profile, app_root, crate::draft::registered_for_storage)
}

fn measure_with(profile: Option<&Path>, root: Option<&Path>,
        registered: impl FnOnce(&Path) -> io::Result<Option<PathBuf>>) -> Snapshot {
    let profile_usage = accounting::measure(profile);
    let shared_drafts = match root.map(registered) {
        None => Some(Amount::Unknown),
        Some(Ok(None)) => Some(Amount::Empty),
        Some(Err(e)) => Some(Amount::Error(e.kind())),
        Some(Ok(Some(path))) => {
            if profile == Some(path.as_path()) { None }
            else {
                let drafts = accounting::measure(Some(&path));
                match (profile, profile_usage.database, drafts.database) {
                    (_, _, Amount::Error(e)) | (Some(_), Amount::Error(e), _) => Some(Amount::Error(e)),
                    (Some(p), _, _) => match crate::draft::same_file_for_storage(p, &path) {
                        Ok(true) => None,
                        Ok(false) => Some(sum_usage(&drafts)),
                        Err(e) => Some(Amount::Error(e.kind())),
                    },
                    _ => Some(sum_usage(&drafts)),
                }
            }
        }
    };
    Snapshot { profile_usage, shared_drafts }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum RowKind {
    Database,
    Wal,
    Shm,
    Journal,
    SharedDrafts,
}

pub(crate) struct Row {
    pub kind: RowKind,
    pub label: &'static str,
    pub value: String,
    pub argb: Option<u32>,
}

pub(crate) struct Presentation {
    pub summary: String,
    pub chart: StorageRing<RowKind>,
    pub files: [Row; 4],
    pub retry: bool,
    pub shared_drafts: Option<Row>,
}

fn bytes(value: u64, catalogs: &[&str]) -> String {
    format_bytes(catalogs, value)
}

impl Presentation {
    pub fn new(snapshot: Option<&Snapshot>, light: bool, catalogs: &[&str]) -> Self {
        let usage = snapshot.map(|s| &s.profile_usage);
        let amounts = usage.map(|u| [&u.database, &u.wal, &u.shm, &u.journal]);
        let amount = usage.map(sum_usage);
        let total = match amount { Some(Amount::Measured(n)) => Some(n), Some(Amount::Empty) => Some(0), _ => None };
        let failed = matches!(amount, Some(Amount::Error(_)));
        // This denominator covers only the SQLite family. Embedded attachments and
        // offline mail have no separately measured file allocation on desktop.
        let reading = Reading { total_bytes: total, breakdown_matches_total: total.is_some(),
            ..Reading::default() };
        let details = Details { present: usage.is_some(), calculating: usage.is_none(),
            refresh_failed: failed, ..Details::default() };
        let header = details.summary(&reading);
        let summary = match header.title {
            Title::Loading => L::ProfileLoading.label(catalogs).into(),
            Title::Unknown if failed => L::ProfileError.label(catalogs).into(),
            Title::Unknown => L::ProfileUnknown.label(catalogs).into(),
            _ => match header.amounts[0] {
                Some(0) => L::ProfileEmpty.label(catalogs).into(),
                Some(value) => profile_total(catalogs, &bytes(value, catalogs)),
                None => unreachable!(),
            },
        };
        let slots = [(RowKind::Database, L::Database), (RowKind::Wal, L::WriteAheadLog),
            (RowKind::Shm, L::SharedMemory), (RowKind::Journal, L::RollbackJournal)];
        let palette = storage_palette(light);
        let mut chart = StorageRing::default();
        let mut segments = [Segment { id: RowKind::Database, weight: 0, argb: 0 }; 4];
        let mut count = 0;
        if let Some(parts) = amounts.filter(|_| total.is_some()) {
            for (i, part) in parts.iter().enumerate() {
                if let Amount::Measured(weight) = **part {
                    if weight != 0 {
                        segments[count] = Segment { id: slots[i].0, weight, argb: palette[i] };
                        count += 1;
                    }
                }
            }
        }
        chart.bind(0, &segments[..count]);
        let files = std::array::from_fn(|i| {
            let arc = chart.arcs().iter().find(|arc| arc.segment.id == slots[i].0);
            Row { kind: slots[i].0, label: slots[i].1.label(catalogs),
                argb: arc.map(|arc| arc.segment.argb),
                value: match amounts.map(|a| a[i]) {
                    None => L::Measuring.label(catalogs).into(),
                    Some(Amount::Unknown) => L::Unknown.label(catalogs).into(),
                    Some(Amount::Error(_)) => L::ReadFailure.label(catalogs).into(),
                    Some(Amount::Empty) => bytes(0, catalogs),
                    Some(Amount::Measured(n)) => {
                        let size = bytes(*n, catalogs);
                        if let Some(denominator) = total.filter(|_| arc.is_some()) {
                            let percent = format_share(catalogs, *n, denominator);
                            amount_and_share(catalogs, &size, &percent)
                        } else { size }
                    }
                },
            }
        });
        let draft_amount = snapshot.and_then(|s| s.shared_drafts);
        let shared_drafts = draft_amount.map(|a| Row {
            kind: RowKind::SharedDrafts, label: L::SharedDrafts.label(catalogs), argb: None,
            value: match a {
                Amount::Empty => bytes(0, catalogs),
                Amount::Measured(n) => bytes(n, catalogs),
                Amount::Unknown => L::Unknown.label(catalogs).into(),
                Amount::Error(_) => L::ReadFailure.label(catalogs).into(),
            },
        });
        Self { summary, chart, files, shared_drafts, retry: failed || matches!(draft_amount, Some(Amount::Error(_))) }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn usage(main: Amount, wal: Amount) -> Snapshot {
        Snapshot { profile_usage: Usage { database: main, wal, shm: Amount::Empty, journal: Amount::Empty }, shared_drafts: None }
    }

    #[test]
    fn loading_unknown_and_empty_do_not_claim_a_share() {
        for reading in [None, Some(usage(Amount::Unknown, Amount::Empty)), Some(usage(Amount::Empty, Amount::Empty))] {
            let ui = Presentation::new(reading.as_ref(), true, &[]);
            assert!(ui.chart.arcs().is_empty());
            assert!(ui.files.iter().all(|row| row.argb.is_none()));
            assert!(!ui.retry);
        }
    }

    #[test]
    fn resolver_absence_failure_and_profile_identity_are_distinct() {
        let path = Path::new("never-created-fixture.db");
        let read = |resolved| measure_with(Some(path), Some(Path::new(".")), |_| resolved);
        assert_eq!(read(Ok(None)).shared_drafts, Some(Amount::Empty));
        assert_eq!(read(Err(io::ErrorKind::PermissionDenied.into())).shared_drafts,
            Some(Amount::Error(io::ErrorKind::PermissionDenied)));
        assert_eq!(read(Ok(Some(path.into()))).shared_drafts, None);
        assert_eq!(measure_with(None, None, |_| unreachable!()).shared_drafts, Some(Amount::Unknown));
    }

    #[test]
    fn draft_aliases_are_hidden_but_distinct_store_bytes_stay_separate() {
        let fixture = crate::tests::Fixture::new();
        let profile = fixture.path();
        let drafts = profile.with_file_name("shared.sqlite3");
        std::fs::write(&profile, [0; 17]).unwrap();
        std::fs::hard_link(&profile, &drafts).unwrap();
        let read = || measure_with(Some(&profile), profile.parent(), |_| Ok(Some(drafts.clone())));
        assert_eq!(read().shared_drafts, None);
        std::fs::remove_file(&drafts).unwrap();
        std::fs::write(&drafts, [0; 2]).unwrap();
        std::fs::write(drafts.with_file_name("shared.sqlite3-wal"), [0; 3]).unwrap();
        let result = read();
        assert_eq!(sum_usage(&result.profile_usage), Amount::Measured(17));
        assert_eq!(result.shared_drafts, Some(Amount::Measured(5)));
        assert_eq!(Presentation::new(Some(&result), true, &[]).chart.arcs()[0].segment.weight, 17);
    }

    #[test]
    fn overflow_keeps_measured_rows_without_a_share() {
        let mut data = usage(Amount::Measured(u64::MAX), Amount::Measured(1));
        data.shared_drafts = Some(Amount::Measured(9));
        let ui = Presentation::new(Some(&data), false, &[]);
        assert!(ui.chart.arcs().is_empty() && ui.retry);
        assert_eq!(ui.summary, L::ProfileError.label(&[]));
        assert_eq!(ui.files[0].value, bytes(u64::MAX, &[]));
        assert!(ui.files.iter().all(|r| r.argb.is_none()));
        assert_eq!(ui.shared_drafts.unwrap().value, bytes(9, &[]));
    }

    #[test]
    fn sidecars_contribute_once_and_partial_results_survive_errors() {
        let mut data = usage(Amount::Measured(2), Amount::Measured(3));
        let ui = Presentation::new(Some(&data), true, &[]);
        assert_eq!(ui.chart.arcs().len(), 2);
        assert_eq!(ui.chart.arcs()[0].end, 0.4);
        assert_eq!(ui.summary, profile_total(&[], &bytes(5, &[])));
        assert!(ui.files[0].value.contains("40%"));
        data.profile_usage.wal = Amount::Error(std::io::ErrorKind::PermissionDenied);
        let ui = Presentation::new(Some(&data), false, &[]);
        assert!(ui.chart.arcs().is_empty() && ui.retry);
        assert_eq!(ui.files[0].value, bytes(2, &[]));
        assert_eq!(ui.files[1].value, L::ReadFailure.label(&[]));
    }
}
