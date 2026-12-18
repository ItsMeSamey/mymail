//! Mutable parser tree, before compact reader projection.
use html5ever::tree_builder::NodeOrText;
use html5ever::{Attribute, QualName};

const MAX_ATTRIBUTES: usize = 128;

pub(super) enum Kind {
    Document,
    Element {
        name: QualName,
        attrs: Vec<Attribute>,
        template: Option<usize>,
    },
    Text(String),
    Omitted,
}

pub(super) struct Node {
    pub parent: Option<usize>,
    pub children: Vec<usize>,
    pub kind: Kind,
}

pub(super) struct Arena {
    pub nodes: Vec<Node>,
    retained_bytes: usize,
}

impl Arena {
    pub fn new() -> Self {
        Self {
            nodes: vec![Node { parent: None, children: Vec::new(), kind: Kind::Document }],
            retained_bytes: 0,
        }
    }

    pub fn create(&mut self, kind: Kind) -> Option<usize> {
        let index = self.nodes.len();
        if index >= crate::MAX_ELEMENTS {
            return None;
        }
        let bytes = match &kind {
            Kind::Element { name, attrs, .. } => {
                if attrs.len() > MAX_ATTRIBUTES {
                    return None;
                }
                attrs.iter().try_fold(name_bytes(name), |total, attr| total.checked_add(attr_bytes(attr)))?
            }
            Kind::Text(text) => text.len(),
            _ => 0,
        };
        charge(&mut self.retained_bytes, bytes)?;
        self.nodes.push(Node { parent: None, children: Vec::new(), kind });
        Some(index)
    }

    pub fn append(&mut self, parent: usize, child: NodeOrText<usize>) -> Option<()> {
        self.insert(parent, None, child)
    }

    pub fn before(&mut self, sibling: usize, child: NodeOrText<usize>) -> Option<()> {
        let parent = self.nodes.get(sibling)?.parent?;
        self.insert(parent, Some(sibling), child)
    }

    pub fn detach(&mut self, node: usize) -> Option<()> {
        if let Some(parent) = self.nodes.get(node)?.parent {
            let siblings = &mut self.nodes.get_mut(parent)?.children;
            let position = siblings.iter().position(|&child| child == node)?;
            siblings.remove(position);
            self.nodes[node].parent = None;
        }
        Some(())
    }

    /// Move the source node's children to the end of the destination's list.
    pub fn reparent(&mut self, node: usize, parent: usize) -> Option<()> {
        self.nodes.get(node)?;
        if node == parent {
            return Some(());
        }
        if !self.can_contain_children(parent) || self.is_ancestor(node, parent) {
            return None;
        }
        for child in std::mem::take(&mut self.nodes[node].children) {
            self.nodes[child].parent = None;
            self.insert(parent, None, NodeOrText::AppendNode(child))?;
        }
        Some(())
    }

    pub fn add_attrs(&mut self, node: usize, attrs: Vec<Attribute>) -> Option<()> {
        let Kind::Element { attrs: known, .. } = &mut self.nodes.get_mut(node)?.kind else {
            return None;
        };
        if attrs.len() > MAX_ATTRIBUTES {
            return None;
        }
        for attr in attrs {
            if known.iter().any(|existing| existing.name.expanded() == attr.name.expanded()) {
                continue;
            }
            if known.len() == MAX_ATTRIBUTES {
                return None;
            }
            charge(&mut self.retained_bytes, attr_bytes(&attr))?;
            known.push(attr);
        }
        Some(())
    }

    pub fn template(&self, node: usize) -> Option<usize> {
        match &self.nodes.get(node)?.kind {
            Kind::Element { template, .. } => *template,
            _ => None,
        }
    }

    fn can_contain_children(&self, node: usize) -> bool {
        self.nodes.get(node).is_some_and(|node| matches!(&node.kind, Kind::Document | Kind::Element { .. }))
    }

    fn is_ancestor(&self, ancestor: usize, mut node: usize) -> bool {
        loop {
            if ancestor == node {
                return true;
            }
            match self.nodes[node].parent {
                Some(parent) => node = parent,
                None => return false,
            }
        }
    }

    fn insert(&mut self, parent: usize, before: Option<usize>, child: NodeOrText<usize>) -> Option<()> {
        if !self.can_contain_children(parent) {
            return None;
        }
        match &child {
            NodeOrText::AppendNode(node) => {
                if matches!(&self.nodes.get(*node)?.kind, Kind::Document) {
                    return None;
                }
                if before == Some(*node) {
                    return Some(());
                }
                // Fresh detached leaf nodes cannot already contain this parent.
                if *node == parent
                    || (!self.nodes[*node].children.is_empty() && self.is_ancestor(*node, parent))
                {
                    return None;
                }
                self.detach(*node)?;
            }
            NodeOrText::AppendText(text) if text.is_empty() => return Some(()),
            NodeOrText::AppendText(_) => {}
        }
        let siblings = &self.nodes[parent].children;
        let pos = match before {
            Some(before) => siblings.iter().position(|&node| node == before)?,
            None => siblings.len(),
        };
        let previous_text = pos.checked_sub(1)
            .map(|prev| siblings[prev])
            .filter(|&prev| matches!(&self.nodes[prev].kind, Kind::Text(_)));
        let index = match (child, previous_text) {
            (NodeOrText::AppendText(text), Some(prev)) => {
                charge(&mut self.retained_bytes, text.len())?;
                if let Kind::Text(previous) = &mut self.nodes[prev].kind {
                    previous.push_str(&text);
                }
                return Some(());
            }
            (NodeOrText::AppendText(text), None) => {
                // Reject before allocating the owned text if a limit would be crossed.
                if self.nodes.len() >= crate::MAX_ELEMENTS
                    || text.len() > crate::MAX_DOM_BYTES - self.retained_bytes
                {
                    return None;
                }
                self.create(Kind::Text(text.to_string()))?
            }
            (NodeOrText::AppendNode(node), Some(prev)) if matches!(&self.nodes[node].kind, Kind::Text(_)) => {
                if let Kind::Text(text) = &mut self.nodes[node].kind {
                    let text = std::mem::take(text);
                    if let Kind::Text(previous) = &mut self.nodes[prev].kind {
                        previous.push_str(&text);
                    }
                }
                return Some(());
            }
            (NodeOrText::AppendNode(node), _) => node,
        };
        self.nodes[index].parent = Some(parent);
        self.nodes[parent].children.insert(pos, index);
        Some(())
    }
}

// Charge names and values per retained occurrence, even when the parser shares
// their backing storage. Parser repairs may retain clones as separate elements.
fn name_bytes(name: &QualName) -> usize {
    name.local.len() + name.ns.len() + name.prefix.as_ref().map_or(0, |prefix| prefix.len())
}

fn attr_bytes(attr: &Attribute) -> usize {
    std::mem::size_of::<Attribute>() + name_bytes(&attr.name) + attr.value.len()
}

fn charge(retained: &mut usize, bytes: usize) -> Option<()> {
    let total = retained.checked_add(bytes)?;
    if total > crate::MAX_DOM_BYTES {
        return None;
    }
    *retained = total;
    Some(())
}
