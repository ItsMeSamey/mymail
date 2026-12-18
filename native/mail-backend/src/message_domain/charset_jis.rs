//! Legacy carrier/JIS inference and the iPhone private-use import mapping.
use alloc::vec::Vec;
#[cfg(feature = "charset")]
use alloc::string::String;

#[cfg(feature = "charset")]
use crate::message_domain::{Headers, IncomingHeader};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum JisVariant {
    Docomo,
    Softbank,
    Kddi,
    Iphone,
}

impl JisVariant {
    pub(super) fn name(self) -> &'static str {
        match self {
            Self::Docomo => "docomo",
            Self::Softbank => "softbank",
            Self::Kddi => "kddi",
            Self::Iphone => "iphone",
        }
    }
}

fn carrier_domain(mut matches: impl FnMut(&str) -> bool) -> Option<JisVariant> {
    const CARRIERS: &[(JisVariant, &[&str])] = &[
        (JisVariant::Docomo, &[
            "docomo.ne.jp", "dwmail.jp", "pdx.ne.jp", "willcom.com", "emnet.ne.jp", "emobile.ne.jp",
        ]),
        (JisVariant::Softbank, &["softbank.ne.jp", "vodafone.ne.jp", "disney.ne.jp", "vertuclub.ne.jp"]),
        (JisVariant::Kddi, &["ezweb.ne.jp", "ido.ne.jp"]),
    ];
    CARRIERS.iter().find_map(|&(variant, domains)| {
        domains.iter().any(|domain| matches(domain)).then_some(variant)
    })
}

fn mailer_variant(mut starts: impl FnMut(&str) -> bool) -> Option<JisVariant> {
    (starts("iPhone Mail ") || starts("iPad Mail ")).then_some(JisVariant::Iphone)
}

/// Match the platform's already parsed first address or first X-Mailer directly
/// in UTF-16. All carrier suffixes and prefixes are ASCII and case-sensitive.
pub fn carrier(units: &[u16], mailer: bool) -> Option<&'static str> {
    let variant = if mailer {
        mailer_variant(|s| units.iter().copied().take(s.len()).eq(s.encode_utf16()))
    } else {
        carrier_domain(|domain| {
            let Some(start) = units.len().checked_sub(domain.len()) else { return false };
            start > 0 && matches!(units[start - 1], 0x40 | 0x2e)
                && units[start..].iter().copied().eq(domain.encode_utf16())
        })
    };
    variant.map(JisVariant::name)
}

#[cfg(feature = "charset")]
pub(super) fn variant(headers: &Headers) -> Option<JisVariant> {
    // JisSupport does not extract the FOR address from Received, so it never
    // contributes a variant. Only the first parsed author is considered.
    if let IncomingHeader::Parsed { value, .. } = headers.incoming_from_with(|phrase| String::from(phrase)) {
        if let Some(variant) = value.first().and_then(|from| carrier_domain(|domain| {
            from.address.strip_suffix(domain).is_some_and(|prefix| prefix.ends_with(['@', '.']))
        })) {
            return Some(variant);
        }
    }
    // Legacy X-Mailer consults the first raw value, with outer trimming but no
    // unfolding or encoded-word decoding.
    let mailer = core::str::from_utf8(headers.first("X-Mailer")?.raw_value()).ok()?;
    let mailer = mailer.trim_matches(|c: char| {
        (c.is_whitespace() && c != '\u{85}') || matches!(c, '\u{1c}'..='\u{1f}')
    });
    mailer_variant(|prefix| mailer.starts_with(prefix))
}

// Exact switch pairs from CharsetSupport.importCodePointFromIphone.
const IPHONE_IMPORT: &[(u16, char)] = &[
    (0xe001, '\u{fe19b}'), (0xe002, '\u{fe19c}'), (0xe003, '\u{fe823}'), (0xe004, '\u{fe19d}'),
    (0xe005, '\u{fe19e}'), (0xe006, '\u{fe4cf}'), (0xe007, '\u{fe4cd}'), (0xe008, '\u{fe4ef}'),
    (0xe009, '\u{fe523}'), (0xe00a, '\u{fe525}'), (0xe00b, '\u{fe528}'), (0xe00c, '\u{fe538}'),
    (0xe00d, '\u{feb96}'), (0xe00e, '\u{feb97}'), (0xe00f, '\u{feb98}'), (0xe010, '\u{feb93}'),
    (0xe011, '\u{feb94}'), (0xe012, '\u{feb95}'), (0xe013, '\u{fe7d5}'), (0xe014, '\u{fe7d2}'),
    (0xe015, '\u{fe7d3}'), (0xe016, '\u{fe7d1}'), (0xe017, '\u{fe7da}'), (0xe018, '\u{fe7d4}'),
    (0xe019, '\u{fe1bd}'), (0xe01a, '\u{fe1be}'), (0xe01b, '\u{fe7e4}'), (0xe01c, '\u{fe7ea}'),
    (0xe01d, '\u{fe7e9}'), (0xe01e, '\u{fe7df}'), (0xe01f, '\u{fe7e3}'), (0xe020, '\u{feb09}'),
    (0xe021, '\u{feb04}'), (0xe022, '\u{feb0c}'), (0xe023, '\u{feb0e}'), (0xe024, '\u{fe01e}'),
    (0xe025, '\u{fe01f}'), (0xe026, '\u{fe020}'), (0xe027, '\u{fe021}'), (0xe028, '\u{fe022}'),
    (0xe029, '\u{fe023}'), (0xe02a, '\u{fe024}'), (0xe02b, '\u{fe025}'), (0xe02c, '\u{fe026}'),
    (0xe02d, '\u{fe027}'), (0xe02e, '\u{fe028}'), (0xe02f, '\u{fe029}'), (0xe030, '\u{fe040}'),
    (0xe031, '\u{fe4d2}'), (0xe032, '\u{fe041}'), (0xe033, '\u{fe512}'), (0xe034, '\u{fe825}'),
    (0xe035, '\u{fe826}'), (0xe036, '\u{fe4b0}'), (0xe037, '\u{fe4bb}'), (0xe038, '\u{fe4b2}'),
    (0xe039, '\u{fe7ec}'), (0xe03a, '\u{fe7f5}'), (0xe03b, '\u{fe4c3}'), (0xe03c, '\u{fe800}'),
    (0xe03d, '\u{fe801}'), (0xe03e, '\u{fe813}'), (0xe03f, '\u{feb82}'), (0xe040, '\u{fe815}'),
    (0xe041, '\u{fe816}'), (0xe042, '\u{fe818}'), (0xe043, '\u{fe980}'), (0xe044, '\u{fe982}'),
    (0xe045, '\u{fe981}'), (0xe046, '\u{fe962}'), (0xe047, '\u{fe983}'), (0xe048, '\u{fe003}'),
    (0xe049, '\u{fe001}'), (0xe04a, '\u{fe000}'), (0xe04b, '\u{fe002}'), (0xe04c, '\u{fe014}'),
    (0xe04d, '\u{fe009}'), (0xe04e, '\u{fe1af}'), (0xe04f, '\u{fe1b8}'), (0xe050, '\u{fe1c0}'),
    (0xe051, '\u{fe1c1}'), (0xe052, '\u{fe1b7}'), (0xe053, '\u{fe1c2}'), (0xe054, '\u{fe1c3}'),
    (0xe055, '\u{fe1bc}'), (0xe056, '\u{fe335}'), (0xe057, '\u{fe330}'), (0xe058, '\u{fe323}'),
    (0xe059, '\u{fe320}'), (0xe05a, '\u{fe4f4}'), (0xe101, '\u{fe52d}'), (0xe102, '\u{fe52e}'),
    (0xe103, '\u{fe52b}'), (0xe104, '\u{fe526}'), (0xe105, '\u{fe329}'), (0xe106, '\u{fe327}'),
    (0xe107, '\u{fe341}'), (0xe108, '\u{fe344}'), (0xe109, '\u{fe1c4}'), (0xe10a, '\u{fe1c5}'),
    (0xe10b, '\u{fe1bf}'), (0xe10c, '\u{fe1b0}'), (0xe10d, '\u{fe7ed}'), (0xe10e, '\u{fe4d1}'),
    (0xe10f, '\u{feb56}'), (0xe110, '\u{fe03c}'), (0xe111, '\u{fe827}'), (0xe112, '\u{fe510}'),
    (0xe113, '\u{fe4f5}'), (0xe114, '\u{feb85}'), (0xe115, '\u{fe7d9}'), (0xe116, '\u{fe4ca}'),
    (0xe117, '\u{fe515}'), (0xe118, '\u{fe03f}'), (0xe119, '\u{fe042}'), (0xe11a, '\u{fe1b2}'),
    (0xe11b, '\u{fe1ae}'), (0xe11c, '\u{fe1b3}'), (0xe11d, '\u{fe4f6}'), (0xe11e, '\u{fe53b}'),
    (0xe11f, '\u{fe537}'), (0xe120, '\u{fe960}'), (0xe121, '\u{fe4bc}'), (0xe122, '\u{fe7fb}'),
    (0xe123, '\u{fe7fa}'), (0xe124, '\u{fe7fd}'), (0xe125, '\u{fe807}'), (0xe126, '\u{fe81d}'),
    (0xe127, '\u{fe81e}'), (0xe128, '\u{fe81f}'), (0xe129, '\u{fe820}'), (0xe12a, '\u{fe81c}'),
    (0xe12b, '\u{fe1b1}'), (0xe12c, '\u{fe81b}'), (0xe12d, '\u{fe80b}'), (0xe12e, '\u{feb32}'),
    (0xe12f, '\u{fe4dd}'), (0xe130, '\u{fe80c}'), (0xe131, '\u{fe7db}'), (0xe132, '\u{fe7d7}'),
    (0xe133, '\u{fe80d}'), (0xe134, '\u{fe7dc}'), (0xe135, '\u{fe7ee}'), (0xe136, '\u{fe7eb}'),
    (0xe137, '\u{fe7f8}'), (0xe138, '\u{feb33}'), (0xe139, '\u{feb34}'), (0xe13a, '\u{feb35}'),
    (0xe13b, '\u{fe509}'), (0xe13c, '\u{feb59}'), (0xe13d, '\u{fe004}'), (0xe13e, '\u{fe4d6}'),
    (0xe13f, '\u{fe505}'), (0xe140, '\u{fe507}'), (0xe141, '\u{fe821}'), (0xe142, '\u{fe52f}'),
    (0xe143, '\u{fe514}'), (0xe144, '\u{feb86}'), (0xe145, '\u{feb87}'), (0xe146, '\u{fe00b}'),
    (0xe147, '\u{fe965}'), (0xe148, '\u{fe546}'), (0xe149, '\u{fe4de}'), (0xe14a, '\u{fe4df}'),
    (0xe14b, '\u{fe531}'), (0xe14c, '\u{feb5e}'), (0xe14d, '\u{fe4b5}'), (0xe14e, '\u{fe7f7}'),
    (0xe14f, '\u{fe7f6}'), (0xe150, '\u{fe7e7}'), (0xe151, '\u{fe506}'), (0xe152, '\u{fe1a1}'),
    (0xe153, '\u{fe4b3}'), (0xe154, '\u{fe4b6}'), (0xe155, '\u{fe4b4}'), (0xe156, '\u{fe4b9}'),
    (0xe157, '\u{fe4ba}'), (0xe158, '\u{fe4b7}'), (0xe159, '\u{fe7e6}'), (0xe15a, '\u{fe7ef}'),
    (0xe201, '\u{fe7f0}'), (0xe202, '\u{fe7e8}'), (0xe203, '\u{feb24}'), (0xe204, '\u{feb19}'),
    (0xe205, '\u{feb61}'), (0xe206, '\u{feb62}'), (0xe207, '\u{feb25}'), (0xe208, '\u{feb1f}'),
    (0xe209, '\u{fe044}'), (0xe20a, '\u{feb20}'), (0xe20b, '\u{fe838}'), (0xe20c, '\u{feb1a}'),
    (0xe20d, '\u{feb1c}'), (0xe20e, '\u{feb1b}'), (0xe20f, '\u{feb1d}'), (0xe210, '\u{fe82c}'),
    (0xe211, '\u{fe82b}'), (0xe212, '\u{feb36}'), (0xe213, '\u{feb37}'), (0xe214, '\u{feb38}'),
    (0xe215, '\u{feb39}'), (0xe216, '\u{feb3a}'), (0xe217, '\u{feb3b}'), (0xe218, '\u{feb3c}'),
    (0xe219, '\u{feb63}'), (0xe21a, '\u{feb64}'), (0xe21b, '\u{feb67}'), (0xe21c, '\u{fe82e}'),
    (0xe21d, '\u{fe82f}'), (0xe21e, '\u{fe830}'), (0xe21f, '\u{fe831}'), (0xe220, '\u{fe832}'),
    (0xe221, '\u{fe833}'), (0xe222, '\u{fe834}'), (0xe223, '\u{fe835}'), (0xe224, '\u{fe836}'),
    (0xe225, '\u{fe837}'), (0xe226, '\u{feb3d}'), (0xe227, '\u{feb3e}'), (0xe228, '\u{feb3f}'),
    (0xe229, '\u{feb81}'), (0xe22a, '\u{feb31}'), (0xe22b, '\u{feb2f}'), (0xe22c, '\u{feb40}'),
    (0xe22d, '\u{feb41}'), (0xe22e, '\u{feb99}'), (0xe22f, '\u{feb9a}'), (0xe230, '\u{feb9b}'),
    (0xe231, '\u{feb9c}'), (0xe232, '\u{feaf8}'), (0xe233, '\u{feaf9}'), (0xe234, '\u{feafa}'),
    (0xe235, '\u{feafb}'), (0xe236, '\u{feaf0}'), (0xe237, '\u{feaf2}'), (0xe238, '\u{feaf1}'),
    (0xe239, '\u{feaf3}'), (0xe23a, '\u{feafc}'), (0xe23b, '\u{feafd}'), (0xe23c, '\u{feafe}'),
    (0xe23d, '\u{feaff}'), (0xe23e, '\u{fe4f8}'), (0xe23f, '\u{fe02b}'), (0xe240, '\u{fe02c}'),
    (0xe241, '\u{fe02d}'), (0xe242, '\u{fe02e}'), (0xe243, '\u{fe02f}'), (0xe244, '\u{fe030}'),
    (0xe245, '\u{fe031}'), (0xe246, '\u{fe032}'), (0xe247, '\u{fe033}'), (0xe248, '\u{fe034}'),
    (0xe249, '\u{fe035}'), (0xe24a, '\u{fe036}'), (0xe24b, '\u{fe037}'), (0xe24c, '\u{feb42}'),
    (0xe24d, '\u{feb27}'), (0xe24e, '\u{feb29}'), (0xe24f, '\u{feb2d}'), (0xe250, '\u{fe839}'),
    (0xe251, '\u{fe83a}'), (0xe252, '\u{feb23}'), (0xe253, '\u{fe1b4}'), (0xe254, '\u{fee77}'),
    (0xe255, '\u{fee78}'), (0xe256, '\u{fee79}'), (0xe257, '\u{fee7a}'), (0xe258, '\u{fee7b}'),
    (0xe259, '\u{fee7c}'), (0xe25a, '\u{fee7d}'), (0xe301, '\u{fe527}'), (0xe302, '\u{fe4d3}'),
    (0xe303, '\u{fe045}'), (0xe304, '\u{fe03d}'), (0xe305, '\u{fe046}'), (0xe306, '\u{fe828}'),
    (0xe307, '\u{fe047}'), (0xe308, '\u{fe048}'), (0xe309, '\u{fe508}'), (0xe30a, '\u{fe803}'),
    (0xe30b, '\u{fe985}'), (0xe30c, '\u{fe987}'), (0xe30d, '\u{feb43}'), (0xe30e, '\u{feb1e}'),
    (0xe30f, '\u{fe50a}'), (0xe310, '\u{fe516}'), (0xe311, '\u{feb58}'), (0xe312, '\u{fe517}'),
    (0xe313, '\u{fe53e}'), (0xe314, '\u{fe50f}'), (0xe315, '\u{feb2b}'), (0xe316, '\u{fe53c}'),
    (0xe317, '\u{fe530}'), (0xe318, '\u{fe4d4}'), (0xe319, '\u{fe4d5}'), (0xe31a, '\u{fe4d7}'),
    (0xe31b, '\u{fe4d8}'), (0xe31c, '\u{fe195}'), (0xe31d, '\u{fe196}'), (0xe31e, '\u{fe197}'),
    (0xe31f, '\u{fe198}'), (0xe320, '\u{fe199}'), (0xe321, '\u{fe4d9}'), (0xe322, '\u{fe4da}'),
    (0xe323, '\u{fe4f0}'), (0xe324, '\u{fe808}'), (0xe325, '\u{fe4f2}'), (0xe326, '\u{fe814}'),
    (0xe327, '\u{feb0d}'), (0xe328, '\u{feb11}'), (0xe329, '\u{feb12}'), (0xe32a, '\u{feb13}'),
    (0xe32b, '\u{feb14}'), (0xe32c, '\u{feb15}'), (0xe32d, '\u{feb16}'), (0xe32e, '\u{feb60}'),
    (0xe32f, '\u{feb68}'), (0xe330, '\u{feb5d}'), (0xe331, '\u{feb5b}'), (0xe332, '\u{feb44}'),
    (0xe333, '\u{feb45}'), (0xe334, '\u{feb57}'), (0xe335, '\u{feb69}'), (0xe336, '\u{feb0a}'),
    (0xe337, '\u{feb0b}'), (0xe338, '\u{fe984}'), (0xe339, '\u{fe964}'), (0xe33a, '\u{fe966}'),
    (0xe33b, '\u{fe967}'), (0xe33c, '\u{fe968}'), (0xe33d, '\u{fe969}'), (0xe33e, '\u{fe96a}'),
    (0xe33f, '\u{fe96b}'), (0xe340, '\u{fe963}'), (0xe341, '\u{fe96c}'), (0xe342, '\u{fe961}'),
    (0xe343, '\u{fe96d}'), (0xe344, '\u{fe96e}'), (0xe345, '\u{fe051}'), (0xe346, '\u{fe052}'),
    (0xe347, '\u{fe053}'), (0xe348, '\u{fe054}'), (0xe349, '\u{fe055}'), (0xe34a, '\u{fe056}'),
    (0xe34b, '\u{fe511}'), (0xe34c, '\u{fe96f}'), (0xe34d, '\u{fe970}'), (0xe401, '\u{fe345}'),
    (0xe402, '\u{fe343}'), (0xe403, '\u{fe340}'), (0xe404, '\u{fe333}'), (0xe405, '\u{fe347}'),
    (0xe406, '\u{fe33c}'), (0xe407, '\u{fe33f}'), (0xe408, '\u{fe342}'), (0xe409, '\u{fe32a}'),
    (0xe40a, '\u{fe33e}'), (0xe40b, '\u{fe33b}'), (0xe40c, '\u{fe32e}'), (0xe40d, '\u{fe32f}'),
    (0xe40e, '\u{fe326}'), (0xe40f, '\u{fe325}'), (0xe410, '\u{fe322}'), (0xe411, '\u{fe33a}'),
    (0xe412, '\u{fe334}'), (0xe413, '\u{fe339}'), (0xe414, '\u{fe336}'), (0xe415, '\u{fe338}'),
    (0xe416, '\u{fe33d}'), (0xe417, '\u{fe32d}'), (0xe418, '\u{fe32c}'), (0xe419, '\u{fe190}'),
    (0xe41a, '\u{fe192}'), (0xe41b, '\u{fe191}'), (0xe41c, '\u{fe193}'), (0xe41d, '\u{fe35b}'),
    (0xe41e, '\u{feb9d}'), (0xe41f, '\u{feb9e}'), (0xe420, '\u{feb9f}'), (0xe421, '\u{feba0}'),
    (0xe422, '\u{feba1}'), (0xe423, '\u{fe351}'), (0xe424, '\u{fe352}'), (0xe425, '\u{fe829}'),
    (0xe426, '\u{fe353}'), (0xe427, '\u{fe358}'), (0xe428, '\u{fe1a0}'), (0xe429, '\u{fe1a2}'),
    (0xe42a, '\u{fe7d6}'), (0xe42b, '\u{fe7dd}'), (0xe42c, '\u{fe80e}'), (0xe42d, '\u{fe7de}'),
    (0xe42e, '\u{fe7e5}'), (0xe42f, '\u{fe7f1}'), (0xe430, '\u{fe7f2}'), (0xe431, '\u{fe7f3}'),
    (0xe432, '\u{fe7f4}'), (0xe433, '\u{fe7fe}'), (0xe434, '\u{fe7e0}'), (0xe435, '\u{fe7e2}'),
    (0xe436, '\u{fe518}'), (0xe437, '\u{feb17}'), (0xe438, '\u{fe519}'), (0xe439, '\u{fe51a}'),
    (0xe43a, '\u{fe51b}'), (0xe43b, '\u{fe51c}'), (0xe43c, '\u{fe007}'), (0xe43d, '\u{fe82a}'),
    (0xe43e, '\u{fe038}'), (0xe43f, '\u{fe971}'), (0xe440, '\u{fe51d}'), (0xe441, '\u{fe1c6}'),
    (0xe442, '\u{fe51e}'), (0xe443, '\u{fe005}'), (0xe444, '\u{fe049}'), (0xe445, '\u{fe51f}'),
    (0xe446, '\u{fe017}'), (0xe447, '\u{fe043}'), (0xe448, '\u{fe513}'), (0xe449, '\u{fe00a}'),
    (0xe44a, '\u{fe00c}'), (0xe44b, '\u{fe008}'), (0xe44c, '\u{fe00d}'), (0xe501, '\u{fe4b8}'),
    (0xe502, '\u{fe804}'), (0xe503, '\u{fe805}'), (0xe504, '\u{fe4bd}'), (0xe505, '\u{fe4be}'),
    (0xe506, '\u{fe4bf}'), (0xe507, '\u{fe802}'), (0xe508, '\u{fe4c0}'), (0xe509, '\u{fe4c4}'),
    (0xe50a, '\u{fe4c5}'), (0xe50b, '\u{fe4e5}'), (0xe50c, '\u{fe4e6}'), (0xe50d, '\u{fe4e7}'),
    (0xe50e, '\u{fe4e8}'), (0xe50f, '\u{fe4e9}'), (0xe510, '\u{fe4ea}'), (0xe511, '\u{fe4eb}'),
    (0xe512, '\u{fe4ec}'), (0xe513, '\u{fe4ed}'), (0xe514, '\u{fe4ee}'), (0xe515, '\u{fe1a4}'),
    (0xe516, '\u{fe1a5}'), (0xe517, '\u{fe1a6}'), (0xe518, '\u{fe1a7}'), (0xe519, '\u{fe1a8}'),
    (0xe51a, '\u{fe1a9}'), (0xe51b, '\u{fe1aa}'), (0xe51c, '\u{fe1ab}'), (0xe51d, '\u{fe4c6}'),
    (0xe51e, '\u{fe1b5}'), (0xe51f, '\u{fe1b6}'), (0xe520, '\u{fe1c7}'), (0xe521, '\u{fe1c8}'),
    (0xe522, '\u{fe1c9}'), (0xe523, '\u{fe1ba}'), (0xe524, '\u{fe1ca}'), (0xe525, '\u{fe1cb}'),
    (0xe526, '\u{fe1cc}'), (0xe527, '\u{fe1cd}'), (0xe528, '\u{fe1ce}'), (0xe529, '\u{fe1cf}'),
    (0xe52a, '\u{fe1d0}'), (0xe52b, '\u{fe1d1}'), (0xe52c, '\u{fe1d2}'), (0xe52d, '\u{fe1d3}'),
    (0xe52e, '\u{fe1d4}'), (0xe52f, '\u{fe1d5}'), (0xe530, '\u{fe1d6}'), (0xe531, '\u{fe1d7}'),
    (0xe532, '\u{fe50b}'), (0xe533, '\u{fe50c}'), (0xe534, '\u{fe50d}'), (0xe535, '\u{fe50e}'),
    (0xe536, '\u{fe553}'), (0xe537, '\u{feb2a}'), (0xe538, '\u{fee70}'), (0xe539, '\u{fee71}'),
    (0xe53a, '\u{fee72}'), (0xe53b, '\u{fee73}'), (0xe53c, '\u{fee74}'), (0xe53d, '\u{fee75}'),
    (0xe53e, '\u{fee76}'),
];

fn mapped(unit: u16) -> Option<char> {
    if !(0xe001..=0xe53e).contains(&unit) { return None; }
    IPHONE_IMPORT.binary_search_by_key(&unit, |pair| pair.0).ok().map(|i| IPHONE_IMPORT[i].1)
}

#[cfg(feature = "charset")]
pub(super) fn import_iphone(text: &str) -> String {
    text.chars().map(|ch| u16::try_from(ch as u32).ok().and_then(mapped).unwrap_or(ch)).collect()
}

/// None preserves the original platform string when no private-use unit maps.
/// Every mapped scalar occupies two UTF-16 units. Preserve other units verbatim,
/// including supplementary characters and malformed input from a legacy codec.
pub fn import_utf16(units: &[u16]) -> Result<Option<Vec<u16>>, alloc::collections::TryReserveError> {
    let Some(first) = units.iter().position(|&u| mapped(u).is_some()) else { return Ok(None) };
    let extra = units[first..].iter().filter(|&&u| (0xe001..=0xe53e).contains(&u)).count();
    let mut output = Vec::new();
    output.try_reserve_exact(units.len().saturating_add(extra))?;
    output.extend_from_slice(&units[..first]);
    for &unit in &units[first..] {
        if let Some(ch) = mapped(unit) {
            output.extend_from_slice(ch.encode_utf16(&mut [0; 2]));
        } else { output.push(unit); }
    }
    Ok(Some(output))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn java_unit_mapping_preserves_holes_and_surrogate_units() {
        assert!(import_utf16(&[0xd800, 0xe000, 0xe0ff, 0xe53f, 0xdc00]).unwrap().is_none());
        let mut input = alloc::vec![0xd800, 0xe000, 0xd83d, 0xde03];
        let mut expected = input.clone();
        assert_eq!(IPHONE_IMPORT.len(), 485);
        for &(unit, scalar) in IPHONE_IMPORT {
            input.push(unit);
            expected.extend_from_slice(scalar.encode_utf16(&mut [0; 2]));
        }
        assert_eq!(import_utf16(&input).unwrap().unwrap(), expected);
    }

    #[test]
    fn exact_mailer_and_carrier_boundary() {
        let name = |text: &str, mailer| carrier(&text.encode_utf16().collect::<Vec<_>>(), mailer);
        assert_eq!(name("a@sub.vodafone.ne.jp", false), Some("softbank"));
        assert_eq!(name("a@notdocomo.ne.jp", false), None);
        assert_eq!(name("a@DOCOMO.NE.JP", false), None);
        assert_eq!(name("iPad Mail 1", true), Some("iphone"));
        assert_eq!(name("iPad Mail", true), None);
    }
}
