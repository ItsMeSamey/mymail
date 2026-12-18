//! Unified search lowering. Absent/legacy integrate leaves drop out of either
//! side of AND/OR and drop a NOT when its child disappears; they are not true.
//! Scope is appended as one required, bound folder predicate. No user value
//! participates in this transformation.
use alloc::{string::String, vec::Vec};

enum Node<'a> {
    Term(&'a str),
    Not(usize),
    Binary(u8, usize, usize),
}
enum Frame {
    Unary,
    Left(u8),
    Right(u8, Option<usize>),
}

fn add<T>(nodes: &mut Vec<T>, node: T) -> Option<usize> {
    nodes.try_reserve(1).ok()?;
    let index = nodes.len();
    nodes.push(node);
    Some(index)
}

pub(super) fn lower(input: &str, pinned: bool) -> Option<String> {
    const SCOPE: &str = "11folder_id\0";
    let mut rest = input;
    let mut nodes = Vec::new();
    let mut pending = Vec::new();
    let root = 'scan: loop {
        let &token = rest.as_bytes().first()?;
        let whole = rest;
        rest = rest.get(1..)?;
        let mut node = match token {
            b'N' => { add(&mut pending, Frame::Unary)?; continue; }
            b'A' | b'O' => { add(&mut pending, Frame::Left(token))?; continue; }
            b'T' | b'I' => None,
            b'0'..=b'2' => {
                let end = rest.find('\0')? + 2;
                let term = whole.get(..end)?;
                rest = whole.get(end..)?;
                Some(add(&mut nodes, Node::Term(term))?)
            }
            _ => return None,
        };
        loop {
            match pending.pop() {
                None => break 'scan node,
                Some(Frame::Unary) => {
                    if let Some(child) = node { node = Some(add(&mut nodes, Node::Not(child))?); }
                }
                Some(Frame::Left(op)) => {
                    add(&mut pending, Frame::Right(op, node))?;
                    continue 'scan;
                }
                Some(Frame::Right(op, left)) => {
                    node = match (left, node) {
                        (Some(l), Some(r)) => Some(add(&mut nodes, Node::Binary(op, l, r))?),
                        (left, right) => left.or(right),
                    };
                }
            }
        }
    };
    if !rest.is_empty() { return None; }
    let mut out = String::new();
    out.try_reserve_exact(input.len().checked_add(SCOPE.len() + 2)?).ok()?;
    if pinned { out.push('P'); }
    if let Some(root) = root {
        out.push('A');
        let mut emit = Vec::new();
        add(&mut emit, root)?;
        while let Some(index) = emit.pop() {
            match nodes.get(index)? {
                Node::Term(term) => out.push_str(term),
                Node::Not(child) => { out.push('N'); add(&mut emit, *child)?; }
                Node::Binary(op, left, right) => {
                    out.push(char::from(*op));
                    add(&mut emit, *right)?;
                    add(&mut emit, *left)?;
                }
            }
        }
    }
    out.push_str(SCOPE);
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn removes_only_designated_leaves_and_keeps_exact_boolean_operators() {
        assert_eq!(lower("NOITT", false), None); // an extra operand is not a tree
        assert_eq!(lower("NOIT", true).as_deref(), Some("P11folder_id\0"));
        assert_eq!(lower("AOI00subject\0NT", false).as_deref(), Some("A00subject\011folder_id\0"));
        assert_eq!(lower("NO00subject\0I", false).as_deref(), Some("AN00subject\011folder_id\0"));
        assert_eq!(lower("11integrate\0", false).as_deref(), Some("A11integrate\011folder_id\0"));
        assert_eq!(lower("A", false), None);
        assert_eq!(lower("00subject", false), None);
    }
}
