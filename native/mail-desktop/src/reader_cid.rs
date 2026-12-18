//! An optional, revision-bound continuation for local multipart/related illustrations.
use super::{children, normalized_id, Body, Node, ReaderKind, Result, Store};
use mail_reader_document::ReaderDocument;
use std::rc::Rc;

#[path="reader_imap_cid.rs"]
mod imap;

const STALE: &str = "The selected message changed.";
const ONE: i64 = 128 * 1024;
const TOTAL: i64 = 256 * 1024;

pub(crate) struct CidPlan {
    connection: Rc<()>,
    revision: i64,
    folder: i64,
    message: i64,
    publication: Publication,
}

enum Publication {
    Stored(Source, Vec<(i64, String, String)>),
    Imap(imap::Original),
}

#[derive(Clone, Copy)]
enum Source {
    Packed { root: i64, scope: i64, leaf: i64 },
    Maildir,
}

impl Store {
    #[cfg(test)]
    pub(crate) fn read_scene_with_cids(&self, folder: i64, id: i64)
        -> Result<(ReaderDocument, Option<CidPlan>)> {
        self.read_scene_with_cids_while(folder, id, || Ok(())).map(|(scene, plan, _)| (scene, plan))
    }

    pub(crate) fn read_scene_with_cids_while(&self, folder: i64, id: i64, check: impl Fn() -> Result<()>)
        -> Result<(ReaderDocument, Option<CidPlan>, super::super::SelectedMetadata)> {
        let mut metadata = super::super::SelectedMetadata::default();
        let (scene, plan) = self.read_selected(folder, id, &check, Some(&mut metadata), |part, selected| {
            let scene = crate::reader::project_while(part, &check)?;
            check()?;
            use super::Selected;
            let plan = if scene.inline_cids.is_empty() { None } else { match selected {
                Selected::ImapOriginal { related: false } => None,
                Selected::ImapOriginal { related: true } => self.imap_plan(folder,id,true,&scene),
                Selected::Stored(root,leaf,tree) if self.is_mirror() => {
                    if tree.len() == 1 && root == id && leaf.id == id && leaf.parent == -1 &&
                        matches!(leaf.body, Body::Leaf(ReaderKind::Html, _, _, 1)) {
                        self.imap_plan(folder,id,false,&scene)
                            .or_else(|| self.maildir_plan(folder,id,&scene))
                    } else { None }
                }
                Selected::Stored(root,leaf,tree) => self.cid_plan(folder, id, root, leaf, tree, &scene),
            }};
            check()?;
            Ok((scene, plan))
        })?;
        Ok((scene, plan, metadata))
    }

    fn cid_plan(&self, folder: i64, message: i64, root: i64, leaf: &Node, tree: &[Node],
                scene: &ReaderDocument) -> Option<CidPlan> {
        // No file rereads or mirror-view guesses. Only a packed, SQLite-backed
        // HTML part from the projection which actually succeeded can own media.
        if !matches!(leaf.body, Body::Leaf(ReaderKind::Html, _, _, 1)) { return None; }
        let mut branch = leaf;
        let mut depth = 0;
        let scope = loop {
            depth += 1;
            if depth > 32 { return None; }
            let p = tree.iter().find(|n| n.id == branch.parent)?;
            if let Body::Related(start, unique) = &p.body {
                let siblings = children(tree,p.id);
                if siblings.iter().any(|n| n.cid_conflict) ||
                    super::related_root(siblings, start, *unique)?.id != branch.id { return None; }
                break p.id;
            }
            // The body selector visited only these supported containers.
            if matches!(p.body, Body::Report) {
                if super::report_head(p, children(tree,p.id))?.id != branch.id { return None; }
            } else if !matches!(p.body, Body::Alternative | Body::First) { return None; }
            branch = p;
        };
        let siblings = children(tree,scope);
        let mut images: Vec<(i64,String,String)> = Vec::new();
        for slot in scene.inline_cids.iter().take(4) {
            let cid = &slot.cid;
            if images.iter().any(|(_,key,_)| key==cid) { continue; }
            let mut matches = siblings.iter().filter(|n| normalized_id(&n.cid)==cid);
            let Some(n) = matches.next() else { continue };
            if matches.next().is_some() { continue; }
            let Body::LocalPng(encoding) = &n.body else { continue };
            let enc = encoding.trim();
            if !["","binary","8bit","7bit","base64","quoted-printable"].iter().any(|k| k.eq_ignore_ascii_case(enc)) { continue; }
            images.push((n.id,cid.clone(),enc.to_owned()));
        }
        if images.is_empty() { return None; }
        // A read-only connection's data_version is meaningful on *that same*
        // connection only. The source row remains pinned during this capture.
        let revision = self.data_version().ok()?;
        Some(CidPlan { connection: Rc::clone(&self.4), revision, folder, message,
            publication: Publication::Stored(Source::Packed { root, scope, leaf:leaf.id }, images) })
    }

    fn maildir_plan(&self, folder: i64, message: i64, scene: &ReaderDocument) -> Option<CidPlan> {
        // The registered Maildir view projects *one* UTF-8 body from this same
        // primary key. Only the importer can establish the winning related scope.
        if folder != 1 { return None; }
        // SAFETY: read_selected holds the selected envelope on this connection
        // at SQLITE_ROW. The sync owner checks the full registered v6 schema.
        if !unsafe { crate::sync::recognizes_maildir_cids(self.0) }.ok()? { return None; }
        let mut images = Vec::new();
        for slot in scene.inline_cids.iter().take(4) {
            if images.iter().any(|(_, key, _)| key == &slot.cid) { continue; }
            // Resolve only the rendered keys. The wire column is not selected.
            let mut q = self.prepare(c"SELECT encoding FROM main.maildir_cids
                WHERE message_id=?1 AND cid=?2 COLLATE BINARY AND typeof(encoding)='text'
                AND length(CAST(encoding AS BLOB))<=16", &[message]).ok()?;
            bind_cid(&q,2,&slot.cid).ok()?;
            if !q.next().ok()? { continue; }
            let enc = q.string(0).ok()?;
            if !matches!(enc.as_str(), "binary"|"8bit"|"7bit"|"base64"|"quoted-printable") { continue; }
            images.push((message,slot.cid.clone(),enc));
        }
        if images.is_empty() { return None; }
        Some(CidPlan { connection: Rc::clone(&self.4), revision: self.data_version().ok()?,
            folder, message, publication: Publication::Stored(Source::Maildir, images) })
    }

    fn maildir_image(&self, message:i64, cid:&str, max:i64) -> Result<super::Statement<'_>> {
        let q = self.prepare(c"SELECT wire FROM main.maildir_cids WHERE message_id=?1
            AND cid=?3 COLLATE BINARY AND typeof(wire)='blob' AND length(wire) BETWEEN 1 AND ?2",
            &[message,max])?;
        bind_cid(&q,3,cid)?;
        Ok(q)
    }

    // Callbacks run on the worker; publish their buffered result only after Ok.
    pub(crate) fn read_cids(&self, plan: CidPlan, mut active: impl FnMut() -> bool,
                            mut image: impl FnMut(&str, &str, &[u8])) -> Result<()> {
        if !active() || !Rc::ptr_eq(&self.4, &plan.connection) || self.data_version()? != plan.revision {
            return Err(STALE.into());
        }
        let stored = match plan.publication {
            Publication::Imap(original) => {
                self.read_imap_images(plan.folder, plan.message, plan.revision, original, &mut active, &mut image)?;
                None
            }
            Publication::Stored(source, images) => Some((source, images)),
        };
        if let Some((source, images)) = stored {
            // Hold the selected envelope at SQLITE_ROW across all image reads.
            let mut pin = match source {
                Source::Packed { root, scope, leaf } => self.prepare(c"SELECT 1 FROM main.messages m
                JOIN main.folders f ON f.id=m.folder_id AND f.visible=1
                JOIN main.message_parts root ON root.id=m.message_part_id AND root.id=root.root AND root.parent=-1
                JOIN main.message_parts scope ON scope.id=?4 AND scope.root=root.id AND lower(scope.mime_type)='multipart/related'
                JOIN main.message_parts leaf ON leaf.id=?5 AND leaf.root=root.id AND lower(leaf.mime_type)='text/html' AND leaf.data_location=1
                WHERE m.id=?1 AND f.id=?2 AND root.id=?3 AND m.deleted=0 AND m.empty=0 AND m.encryption_type IS NULL",
                &[plan.message,plan.folder,root,scope,leaf])?,
                Source::Maildir => self.prepare(c"SELECT 1 FROM main.maildir_messages m
                    JOIN main.maildir_bodies b ON b.id=m.id AND b.html=1
                    WHERE m.id=?1 AND ?2=1 AND (m.flags & 8)=0",
                    &[plan.message,plan.folder])?,
            };
            if !pin.next()? || self.data_version()? != plan.revision { return Err(STALE.into()); }
            // The pin holds a fresh snapshot of the same selected HTML publication.
            if matches!(source, Source::Maildir)
                && !unsafe { crate::sync::recognizes_maildir_cids(self.0) }? { return Err(STALE.into()); }
            let mut remaining = TOTAL;
            for (id,cid,encoding) in images {
                if !active() { return Err(STALE.into()); }
                if remaining == 0 { break; }
                let mut q = match source {
                    Source::Packed { root, scope, .. } => self.prepare(c"SELECT data FROM main.message_parts WHERE id=?1 AND root=?2 AND parent=?3
                    AND lower(mime_type)='image/png' AND data_location=1 AND typeof(data)='blob'
                    AND length(data) BETWEEN 1 AND ?4", &[id,root,scope,ONE.min(remaining)])?,
                    Source::Maildir => self.maildir_image(id,&cid,ONE.min(remaining))?,
                };
                if q.next()? {
                    let data = q.bytes(0)?;
                    remaining -= data.len() as i64;
                    if !active() { return Err(STALE.into()); }
                    image(&cid,&encoding,data);
                }
            }
        }
        // Releasing the snapshot allows a concurrent WAL commit to become visible.
        if !active() || self.data_version()? != plan.revision { return Err(STALE.into()); }
        Ok(())
    }
}

fn bind_cid(q: &super::Statement<'_>, index:i32, cid:&str) -> Result<()> {
    if cid.is_empty() || cid.len() > 256 { return Err("Invalid inline image identifier.".into()); }
    // The statement is live and unstepped; SQLite copies the exact-case ID.
    unsafe { crate::sync::sqlite::bind_text_value(q.raw,index,cid) }
}

#[cfg(test)]
#[path="reader_maildir_cid_tests.rs"]
mod maildir_tests;
