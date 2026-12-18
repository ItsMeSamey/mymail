//! The IMAP cache holds the complete original, not an image table. A plan owns
//! only identity and rendered names; the original and HTML stay in SQLite.
use super::{CidPlan, Publication, ReaderDocument, Result, Store, STALE};
use std::rc::Rc;

pub(super) struct Original {
    epoch: i64,
    uid: i64,
    fallback: bool,
    slots: Vec<String>,
}

impl Store {
    // The selected message still pins the reader snapshot. Avoid loading the
    // raw payload here: a canceled or unpainted scene should need no MIME pass.
    pub(super) fn imap_plan(&self, folder: i64, message: i64, fallback: bool,
                            scene: &ReaderDocument) -> Option<CidPlan> {
        let q = self.selected_imap_entry(folder, message, fallback, false).ok()?;
        if super::super::number(&q, 1) != 1 || super::super::number(&q, 5) != 1 { return None; }
        let original = Original {
            epoch: super::super::number(&q, 3), uid: super::super::number(&q, 4), fallback,
            slots: scene.inline_cids.iter().take(4).map(|slot| slot.cid.clone()).collect(),
        };
        Some(CidPlan { connection: Rc::clone(&self.4), revision: self.data_version().ok()?,
            folder, message, publication: Publication::Imap(original) })
    }

    pub(super) fn read_imap_images(&self, folder: i64, message: i64, revision: i64,
        original: Original, active: &mut impl FnMut() -> bool,
        image: &mut impl FnMut(&str, &str, &[u8])) -> Result<()> {
        // Re-pin before verifying the canonical payload, active feed, projection
        // and overlay. No staged epoch, deleted row, or arbitrary view can supply bytes.
        let mut pin = self.prepare(c"SELECT 1 FROM main.messages m JOIN main.folders f
            ON f.id=m.folder_id AND f.visible=1
            JOIN main.imap_messages i ON i.id=m.id AND i.epoch=?3 AND i.uid=?4
            WHERE m.id=?1 AND m.message_part_id=m.id AND m.folder_id=?2 AND m.deleted=0
              AND m.empty=0 AND m.encryption_type IS NULL AND i.text_start IS NULL",
            &[message,folder,original.epoch,original.uid])?;
        if !pin.next()? || self.data_version()? != revision || !active() { return Err(STALE.into()); }
        let raw = self.selected_imap_entry(folder, message, original.fallback, true)?;
        if super::super::number(&raw, 1) != 1 || !active() { return Err(STALE.into()); }

        // Compare the actual published HTML source, not the visible text or an
        // individual cid: URI. A repair may not be the original's chosen leaf.
        let mut selected = self.prepare(c"SELECT CASE WHEN mime_type='text/html'
            AND typeof(data)='blob' AND length(data) BETWEEN 1 AND 1048576 THEN data END
            FROM main.message_parts WHERE id=?1 AND root=?1 AND parent=-1", &[message])?;
        if selected.next()? == original.fallback { return Err(STALE.into()); }
        let expected = if original.fallback { None } else { Some(selected.bytes(0)?) };
        if !active() { return Err(STALE.into()); }
        crate::sync::cached_reader_images(raw.bytes(0)?, expected, original.slots, active, image)
            .ok_or_else(|| STALE.into())
    }
}
