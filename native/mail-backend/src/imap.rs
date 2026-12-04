use alloc::vec::Vec;

#[derive(Debug, PartialEq, Eq)]
pub enum PlanError {
    EmptyInput,
    NoGroups,
    TooLong,
    OutOfMemory,
}

fn decimal(value: i64, buffer: &mut [u8; 20]) -> &[u8] {
    let mut magnitude = value.unsigned_abs();
    let mut pos = buffer.len();
    loop {
        pos -= 1;
        buffer[pos] = b'0' + (magnitude % 10) as u8;
        magnitude /= 10;
        if magnitude == 0 {
            break;
        }
    }
    if value < 0 {
        pos -= 1;
        buffer[pos] = b'-';
    }
    &buffer[pos..]
}

/// Plan one batch. The byte budget excludes the prefix, suffix and their
/// separators. Newlines delimit complete groups of ASCII UID tokens.
pub fn plan(ids: &mut [i64], budget: i64) -> Result<Vec<u8>, PlanError> {
    if ids.is_empty() {
        return Err(PlanError::EmptyInput);
    }
    ids.sort_unstable();
    let mut output = Vec::new();
    let mut line_bytes = 0usize;
    for emit_ranges in [false, true] {
        let mut i = 0;
        while i < ids.len() {
            let mut first = ids[i];
            let mut last = first;
            i += 1;
            while i < ids.len() && (ids[i] == last || last.checked_add(1) == Some(ids[i])) {
                last = ids[i];
                i += 1;
            }
            // The legacy signed-ID grouper used -1 as its open-range sentinel.
            // A run starting with -1,0 lost -1 and used 0 as its range start.
            if first == -1 && last >= 0 {
                if last == 0 {
                    continue;
                }
                first = 0;
            }
            let is_range = last != first;
            if is_range != emit_ranges {
                continue;
            }

            let mut start_buf = [0; 20];
            let mut end_buf = [0; 20];
            let start = decimal(first, &mut start_buf);
            let end = if is_range { decimal(last, &mut end_buf) } else { &[] };
            let token_bytes = start.len() + usize::from(is_range) + end.len();
            if token_bytes as i64 > budget {
                return Err(PlanError::TooLong);
            }
            output.try_reserve(token_bytes + 1).map_err(|_| PlanError::OutOfMemory)?;
            if line_bytes != 0 {
                if line_bytes as i64 + 1 + token_bytes as i64 > budget {
                    output.push(b'\n');
                    line_bytes = 0;
                } else {
                    output.push(b',');
                    line_bytes += 1;
                }
            }
            output.extend_from_slice(start);
            if is_range {
                output.push(b':');
                output.extend_from_slice(end);
            }
            line_bytes += token_bytes;
        }
    }
    if output.is_empty() {
        return Err(PlanError::NoGroups);
    }
    Ok(output)
}
