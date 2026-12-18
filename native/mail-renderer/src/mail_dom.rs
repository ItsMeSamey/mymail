// The host has already parsed HTML and removed inactive subtrees. Keeping the
// byte reader independent of JNI also lets host tests exercise the Android path.
use crate::mail_names::NAMES;
use crate::node::{Attribute, ElementData, NodeData, Tree};
use markup5ever::LocalName;

fn string<'a>(input: &mut &'a [u8]) -> Result<&'a str, &'static str> {
    let (size, rest) = input
        .split_first_chunk::<4>()
        .ok_or("Missing string length")?;
    let size = u32::from_be_bytes(*size) as usize;
    let (text, rest) = rest.split_at_checked(size).ok_or("Invalid string length")?;
    *input = rest;
    std::str::from_utf8(text).map_err(|_| "Invalid UTF-8 in DOM")
}

// High-bit tokens are common HTML names in MailDom.java. A zero high byte
// starts the original length-prefixed UTF-8 encoding for arbitrary names.
fn name(input: &mut &[u8]) -> Result<Option<LocalName>, &'static str> {
    if let Some((&token, rest)) = input.split_first() {
        if token >= 128 {
            *input = rest;
            return NAMES
                .get(usize::from(token - 128))
                .cloned()
                .map(Some)
                .ok_or("Unknown HTML name token");
        }
    }
    let value = string(input)?;
    Ok((!value.is_empty()).then(|| LocalName::from(value)))
}

pub(crate) fn decode(mut input: &[u8]) -> Result<Tree, &'static str> {
    let mut tree = Tree::new();
    let mut parents = vec![0];
    while let Some((&kind, rest)) = input.split_first() {
        input = rest;
        let parent = *parents.last().ok_or("Missing parent")?;
        if kind == 0 {
            if parent == 0 {
                return Err("Unbalanced message DOM");
            }
            tree.close(parent);
            parents.pop();
            continue;
        }
        if tree.entries.len() >= crate::MAX_ELEMENTS || parents.len() > crate::MAX_DEPTH {
            return Err("Message DOM exceeds node or depth limit");
        }
        let data = match kind {
            1 => {
                let tag = name(&mut input)?.ok_or("Missing element name")?;
                let start = tree.attrs.len() as u32;
                while let Some(key) = name(&mut input)? {
                    tree.attrs.push(Attribute {
                        name: key,
                        value: string(&mut input)?.into(),
                    });
                }
                let index = tree.elements.len() as u16;
                tree.elements
                    .push(ElementData::new(tag, start..tree.attrs.len() as u32));
                NodeData::Element(index)
            }
            2 => {
                let index = (tree.text_offsets.len() - 1) as u16;
                tree.text.push_str(string(&mut input)?);
                tree.text_offsets.push(tree.text.len() as u32);
                NodeData::Text(index)
            }
            _ => return Err("Invalid message DOM node"),
        };
        let id = tree.create(data, parent);
        if kind == 1 {
            parents.push(id);
        }
    }
    if parents.len() != 1 {
        return Err("Incomplete message DOM");
    }
    tree.close(0);
    Ok(tree)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn name_tokens_preserve_the_literal_atom() {
        for (i, expected) in NAMES.iter().enumerate() {
            let code = 128 + i as u8;
            let literal: &str = expected.as_ref();
            let mut input = vec![code];
            assert_eq!(name(&mut input.as_slice()).unwrap().unwrap(), *expected);
            input.clear();
            input.extend_from_slice(&(literal.len() as u32).to_be_bytes());
            input.extend_from_slice(literal.as_bytes());
            assert_eq!(name(&mut input.as_slice()).unwrap().unwrap(), *expected);
        }
        assert!(name(&mut &[255][..]).is_err());
    }
}
