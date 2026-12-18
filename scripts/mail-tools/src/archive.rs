//! Metadata walks must retain every central-directory occurrence. Do not
//! substitute ZipArchive::by_index here: zip 9 indexes by name first.
use std::io::{Read, Seek, SeekFrom};
use zip::{result::{ZipError, ZipResult}, unstable::read::ZipIterable};

pub(crate) fn records<R: Read + Seek>(reader: R) -> ZipResult<ZipIterable<R>> {
    Ok(ZipIterable::try_new(reader, Default::default())?.enforce_header_consistency(true))
}

// The existing APK and notice reports use the original central name, not a
// Unicode Path alias or zip 9's UTF-8 guess for unflagged bytes. ZipIterable
// seeks back to the next record after external reads through reader_mut().
pub(crate) fn central_name(reader: &mut (impl Read + Seek), offset: u64) -> ZipResult<String> {
    reader.seek(SeekFrom::Start(offset))?;
    let mut header = [0u8; 46];
    reader.read_exact(&mut header)?;
    if !header.starts_with(b"PK\x01\x02") {
        return Err(ZipError::InvalidArchive("Invalid ZIP central signature".into()));
    }
    let mut name = vec![0; usize::from(u16::from_le_bytes([header[28], header[29]]))];
    reader.read_exact(&mut name)?;
    if header[9] & 8 != 0 {
        return Ok(match String::from_utf8(name) {
            Ok(name) => name,
            Err(error) => String::from_utf8_lossy(error.as_bytes()).into_owned(),
        });
    }
    if name.is_ascii() {
        return String::from_utf8(name).map_err(|_| ZipError::InvalidArchive("Invalid ASCII name".into()));
    }
    Ok(name.into_iter().map(|b| match b {
        0..=127 => char::from(b),
        _ => CP437[usize::from(b - 128)],
    }).collect())
}

// IBM code page 437, upper half. ASCII control codes stay unchanged.
const CP437: [char; 128] = [
    '\u{00c7}', '\u{00fc}', '\u{00e9}', '\u{00e2}', '\u{00e4}', '\u{00e0}', '\u{00e5}', '\u{00e7}',
    '\u{00ea}', '\u{00eb}', '\u{00e8}', '\u{00ef}', '\u{00ee}', '\u{00ec}', '\u{00c4}', '\u{00c5}',
    '\u{00c9}', '\u{00e6}', '\u{00c6}', '\u{00f4}', '\u{00f6}', '\u{00f2}', '\u{00fb}', '\u{00f9}',
    '\u{00ff}', '\u{00d6}', '\u{00dc}', '\u{00a2}', '\u{00a3}', '\u{00a5}', '\u{20a7}', '\u{0192}',
    '\u{00e1}', '\u{00ed}', '\u{00f3}', '\u{00fa}', '\u{00f1}', '\u{00d1}', '\u{00aa}', '\u{00ba}',
    '\u{00bf}', '\u{2310}', '\u{00ac}', '\u{00bd}', '\u{00bc}', '\u{00a1}', '\u{00ab}', '\u{00bb}',
    '\u{2591}', '\u{2592}', '\u{2593}', '\u{2502}', '\u{2524}', '\u{2561}', '\u{2562}', '\u{2556}',
    '\u{2555}', '\u{2563}', '\u{2551}', '\u{2557}', '\u{255d}', '\u{255c}', '\u{255b}', '\u{2510}',
    '\u{2514}', '\u{2534}', '\u{252c}', '\u{251c}', '\u{2500}', '\u{253c}', '\u{255e}', '\u{255f}',
    '\u{255a}', '\u{2554}', '\u{2569}', '\u{2566}', '\u{2560}', '\u{2550}', '\u{256c}', '\u{2567}',
    '\u{2568}', '\u{2564}', '\u{2565}', '\u{2559}', '\u{2558}', '\u{2552}', '\u{2553}', '\u{256b}',
    '\u{256a}', '\u{2518}', '\u{250c}', '\u{2588}', '\u{2584}', '\u{258c}', '\u{2590}', '\u{2580}',
    '\u{03b1}', '\u{00df}', '\u{0393}', '\u{03c0}', '\u{03a3}', '\u{03c3}', '\u{00b5}', '\u{03c4}',
    '\u{03a6}', '\u{0398}', '\u{03a9}', '\u{03b4}', '\u{221e}', '\u{03c6}', '\u{03b5}', '\u{2229}',
    '\u{2261}', '\u{00b1}', '\u{2265}', '\u{2264}', '\u{2320}', '\u{2321}', '\u{00f7}', '\u{2248}',
    '\u{00b0}', '\u{2219}', '\u{00b7}', '\u{221a}', '\u{207f}', '\u{00b2}', '\u{25a0}', '\u{00a0}',
];
