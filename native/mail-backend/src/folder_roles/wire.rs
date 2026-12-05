//! Version 1 consists of UTF-16 units, with little-word-first u32 lengths and i64 IDs.
//! Text is length-delimited, never decoded, terminated, normalized or used as an account key.
use super::{discover, preview, reconcile, Attributes, Choice, DiscoveryError, Folder, ListRow, Role, SELECTABLE};
use alloc::vec::Vec;
use core::{mem, slice};

#[derive(Clone, Copy)]
enum Error { Input = 1, Memory = 2 }

struct Reader<'a>(&'a [u16]);

impl<'a> Reader<'a> {
    fn take(&mut self, count: usize) -> Result<&'a [u16], Error> {
        let (head, tail) = self.0.split_at_checked(count).ok_or(Error::Input)?;
        self.0 = tail;
        Ok(head)
    }
    fn word(&mut self) -> Result<u16, Error> { Ok(self.take(1)?[0]) }
    fn boolean(&mut self) -> Result<bool, Error> {
        match self.word()? { 0 => Ok(false), 1 => Ok(true), _ => Err(Error::Input) }
    }
    fn count(&mut self) -> Result<usize, Error> {
        let w = self.take(2)?;
        Ok((u32::from(w[0]) | (u32::from(w[1]) << 16)) as usize)
    }
    fn id(&mut self) -> Result<i64, Error> {
        let words = self.take(4)?;
        Ok(words.iter().rev().fold(0, |value, &w| (value << 16) | i64::from(w)))
    }
    fn text(&mut self) -> Result<&'a [u16], Error> {
        let len = self.count()?;
        self.take(len)
    }
    fn role(&mut self) -> Result<Role, Error> {
        [Role::Regular, Role::Inbox, Role::Archive, Role::Drafts, Role::Sent, Role::Spam,
            Role::Trash, Role::Outbox].get(usize::from(self.word()?)).copied().ok_or(Error::Input)
    }
}

fn row_index(index: Option<usize>) -> i32 { index.map_or(-1, |i| i as i32) }

fn process(input: &[u16], output: &mut [i32]) -> Result<(), Error> {
    let mut r = Reader(input);
    match r.word()? {
        4 => {
            let host = r.text()?;
            let subscribed = r.boolean()?;
            let count = r.count()?;
            if count > r.0.len() / 2 { return Err(Error::Input); }
            let mut dictionary = Vec::new();
            dictionary.try_reserve_exact(count).map_err(|_| Error::Memory)?;
            for _ in 0..count {
                let flags = r.count()?;
                let mut attrs = Attributes::default();
                for _ in 0..flags { attrs.add(r.text()?); }
                dictionary.push(attrs);
            }
            if output.len() > r.0.len() / 4 { return Err(Error::Input); }
            let mut rows = Vec::new();
            rows.try_reserve_exact(output.len()).map_err(|_| Error::Memory)?;
            for _ in 0..output.len() {
                let name = r.text()?;
                let attrs = *dictionary.get(r.count()?).ok_or(Error::Input)?;
                rows.push(ListRow { name, attrs });
            }
            discover(host, subscribed, &rows, output).map_err(|error| match error {
                DiscoveryError::WrongSize => Error::Input,
                DiscoveryError::Allocation => Error::Memory,
            })?;
        }
        1 if output.len() == 11 => {
            let mut choices = [Choice::default(); 5];
            for choice in &mut choices {
                choice.manual = r.boolean()?;
                if r.boolean()? { choice.id = Some(r.id()?); }
                if r.boolean()? { choice.imported = Some(r.text()?); }
            }
            let count = r.count()?;
            if count > r.0.len() / 7 { return Err(Error::Input); }
            let mut rows = Vec::new();
            rows.try_reserve_exact(count).map_err(|_| Error::Memory)?;
            for _ in 0..count {
                rows.push(Folder { id: r.id()?, role: r.role()?, server_id: r.text()? });
            }
            output[0] = row_index(rows.iter().position(|f| f.role == Role::Inbox));
            for (result, pair) in reconcile(&rows, choices).iter().zip(output[1..].chunks_exact_mut(2)) {
                pair[0] = row_index(result.row);
                pair[1] = i32::from(result.manual);
            }
        }
        2 if output.len() == SELECTABLE.len() => {
            let roles = r.take(r.0.len())?;
            if roles.iter().any(|&v| v > Role::Outbox as u16) { return Err(Error::Input); }
            for (slot, kind) in output.iter_mut().zip(SELECTABLE) {
                *slot = row_index(preview(roles, kind));
            }
        }
        _ => return Err(Error::Input),
    }
    if r.0.is_empty() { Ok(()) } else { Err(Error::Input) }
}

/// # Safety
/// Input and output must be non-overlapping, aligned, valid for their declared counts,
/// and exclusively borrowed (output) or readable (input) for this synchronous call.
#[no_mangle]
pub unsafe extern "C" fn mail_folder_roles_v1(
    input: *const u16, n: usize, output: *mut i32, m: usize,
) -> i32 {
    if input.is_null() || n > isize::MAX as usize / mem::size_of::<u16>() ||
        m > isize::MAX as usize / mem::size_of::<i32>() || m > i32::MAX as usize ||
        (m != 0 && output.is_null()) { return Error::Input as i32; }
    let input = unsafe { slice::from_raw_parts(input, n) };
    let output = if m == 0 { &mut [] } else { unsafe { slice::from_raw_parts_mut(output, m) } };
    process(input, output).map_or_else(|error| error as i32, |()| 0)
}

#[cfg(test)]
mod tests {
    use super::process;
    use alloc::vec;

    #[test]
    fn dictionary_batch_checks_indices_and_preserves_length_above_one_word() {
        // Empty host, LIST, one empty attribute set, then a 65536-unit server ID and a set index.
        let mut packet = vec![4, 0, 0, 0, 1, 0, 0, 0, 0, 1];
        packet.resize(packet.len() + 65_536, 0xd800);
        packet.extend([0, 0]);
        let mut result = [-1];
        assert!(process(&packet, &mut result).is_ok());
        assert_eq!(result, [0]);
        let length = packet.len();
        packet[length - 2] = 1;
        assert!(process(&packet, &mut result).is_err());
        assert!(process(&packet[..length - 2], &mut result).is_err());
    }
}
